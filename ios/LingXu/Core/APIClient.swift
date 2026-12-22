import Foundation

enum APIError: LocalizedError {
    case message(String, status: Int)
    case unauthorized

    var errorDescription: String? {
        switch self {
        case .message(let text, _): return text
        case .unauthorized: return "连接凭据已失效，请重新登录"
        }
    }

    var statusCode: Int {
        switch self {
        case .message(_, let status): return status
        case .unauthorized: return 401
        }
    }
}

/// Stateless HTTP client for the LingXu server. Auth token and base URL are
/// injected by `AppModel`; every request is a short-lived async URLSession task
/// so there is no shared mutable request state.
final class APIClient: @unchecked Sendable {
    static let defaultServerUrl = "https://lingxuapp.asia/meeting"

    var authToken: String?
    var baseUrl: String = APIClient.defaultServerUrl
    var onUnauthorized: (() -> Void)?

    private let session: URLSession
    private let decoder: JSONDecoder
    private let encoder: JSONEncoder

    init() {
        let configuration = URLSessionConfiguration.default
        configuration.timeoutIntervalForRequest = 60
        configuration.timeoutIntervalForResource = 600
        configuration.waitsForConnectivity = false
        configuration.requestCachePolicy = .reloadIgnoringLocalCacheData
        configuration.httpCookieStorage = nil
        configuration.httpShouldSetCookies = false
        session = URLSession(configuration: configuration)

        decoder = JSONDecoder()
        decoder.keyDecodingStrategy = .convertFromSnakeCase
        encoder = JSONEncoder()
        encoder.keyEncodingStrategy = .convertToSnakeCase
    }

    // MARK: - URL helpers

    static func normalizeServerUrl(_ raw: String) -> String {
        var value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        while value.hasSuffix("/") { value.removeLast() }
        return value
    }

    /// Mirrors the Android client: HTTPS only, except loopback cleartext in debug builds.
    static func validateServerUrl(_ raw: String) -> String? {
        let value = normalizeServerUrl(raw)
        if value.isEmpty { return "请填写服务器地址" }
        guard let components = URLComponents(string: value),
              let scheme = components.scheme?.lowercased(),
              scheme == "https" || scheme == "http",
              let host = components.host, !host.isEmpty,
              components.user == nil, components.password == nil,
              components.query == nil, components.fragment == nil
        else {
            return "服务器地址必须以 https:// 开头"
        }
        if scheme == "http" {
            #if DEBUG
            return nil
            #else
            return "正式版只允许 HTTPS 服务器地址，请改用 https:// 地址"
            #endif
        }
        return nil
    }

    private func endpoint(_ base: String, _ path: String, query: [URLQueryItem]? = nil) throws -> URL {
        guard var components = URLComponents(string: base + path) else {
            throw APIError.message("服务器地址无效", status: 400)
        }
        if let query, !query.isEmpty { components.queryItems = query }
        guard let url = components.url else {
            throw APIError.message("服务器地址无效", status: 400)
        }
        return url
    }

    private static func escapePath(_ value: String) -> String {
        value.addingPercentEncoding(withAllowedCharacters: .urlPathAllowed) ?? value
    }

    // MARK: - Transport

    private func sendRaw(
        method: String,
        url: URL,
        body: Data? = nil,
        contentType: String? = nil,
        token: String? = nil,
        authenticated: Bool = false,
        extraHeaders: [String: String] = [:],
        timeout: TimeInterval? = nil
    ) async throws -> Data {
        var request = URLRequest(url: url)
        request.httpMethod = method
        request.httpBody = body
        if let timeout { request.timeoutInterval = timeout }
        if let contentType { request.setValue(contentType, forHTTPHeaderField: "Content-Type") }
        if let token { request.setValue("Bearer \(token)", forHTTPHeaderField: "Authorization") }
        for (key, value) in extraHeaders {
            request.setValue(value, forHTTPHeaderField: key)
        }

        let result: (Data, URLResponse)
        do {
            result = try await session.data(for: request)
        } catch is CancellationError {
            throw CancellationError()
        } catch let error as URLError {
            if error.code == .cancelled { throw CancellationError() }
            throw APIError.message(Self.connectionMessage(error), status: 0)
        } catch {
            throw APIError.message("无法连接服务，请检查网络后重试", status: 0)
        }
        let data = result.0
        let response = result.1

        guard let http = response as? HTTPURLResponse else {
            throw APIError.message("服务器响应异常，请稍后重试", status: 0)
        }
        guard (200..<300).contains(http.statusCode) else {
            if authenticated && http.statusCode == 401 {
                onUnauthorized?()
                throw APIError.unauthorized
            }
            throw parseError(data, status: http.statusCode)
        }
        return data
    }

    private static func connectionMessage(_ error: URLError) -> String {
        switch error.code {
        case .serverCertificateHasBadDate, .serverCertificateUntrusted, .serverCertificateNotYetValid,
             .serverCertificateHasUnknownRoot, .clientCertificateRejected, .clientCertificateRequired,
             .secureConnectionFailed:
            return "安全连接校验失败，请检查手机日期、时间和网络后重试"
        case .cannotFindHost, .dnsLookupFailed:
            return "暂时无法解析服务地址，请检查网络或更换网络后重试"
        case .timedOut:
            return "连接服务超时，请稍后重试或更换网络"
        default:
            return "无法连接服务，请检查网络后重试"
        }
    }

    private func parseError(_ data: Data, status: Int) -> APIError {
        if let object = try? JSONSerialization.jsonObject(with: data) as? [String: Any],
           let detail = object["detail"] {
            if let text = detail as? String, !text.isEmpty {
                return APIError.message(text, status: status)
            }
            // FastAPI validation errors contain the rejected input; never echo it back.
            return APIError.message("请求格式不正确，请核对输入字段", status: status)
        }
        return APIError.message("服务器返回 \(status)", status: status)
    }

    private func decode<T: Decodable>(_ type: T.Type, from data: Data) throws -> T {
        do {
            return try decoder.decode(type, from: data)
        } catch {
            #if DEBUG
            print("[LingXu] decode \(T.self) failed: \(error)")
            #endif
            throw APIError.message("服务器返回了无法识别的数据，请稍后重试", status: 0)
        }
    }

    private func authorized(
        _ path: String,
        method: String = "GET",
        query: [URLQueryItem]? = nil,
        body: Data? = nil,
        contentType: String? = nil
    ) async throws -> Data {
        guard let token = authToken, !token.isEmpty else { throw APIError.unauthorized }
        let url = try endpoint(baseUrl, path, query: query)
        let type = contentType ?? (body == nil ? nil : "application/json; charset=utf-8")
        return try await sendRaw(
            method: method,
            url: url,
            body: body,
            contentType: type,
            token: token,
            authenticated: true
        )
    }

    // MARK: - Account & pairing (explicit server URL)

    func login(serverUrl: String, email: String, password: String) async throws -> AccountSession {
        struct Body: Encodable { let email: String; let password: String }
        let url = try endpoint(serverUrl, "/api/v1/accounts/login")
        let body = try encoder.encode(Body(
            email: email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            password: password
        ))
        let data = try await sendRaw(
            method: "POST", url: url, body: body,
            contentType: "application/json; charset=utf-8", timeout: 40
        )
        return try decode(AccountSession.self, from: data)
    }

    func requestRegistrationCode(serverUrl: String, inviteCode: String, email: String) async throws {
        struct Body: Encodable { let inviteCode: String; let email: String }
        let url = try endpoint(serverUrl, "/api/v1/accounts/registration-codes")
        let body = try encoder.encode(Body(
            inviteCode: inviteCode.trimmingCharacters(in: .whitespacesAndNewlines),
            email: email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased()
        ))
        _ = try await sendRaw(
            method: "POST", url: url, body: body,
            contentType: "application/json; charset=utf-8", timeout: 40
        )
    }

    func registerAccount(
        serverUrl: String,
        inviteCode: String,
        email: String,
        password: String,
        verificationCode: String,
        displayName: String
    ) async throws -> AccountSession {
        struct Body: Encodable {
            let inviteCode: String
            let email: String
            let password: String
            let verificationCode: String
            let displayName: String
        }
        let url = try endpoint(serverUrl, "/api/v1/accounts/register")
        let body = try encoder.encode(Body(
            inviteCode: inviteCode.trimmingCharacters(in: .whitespacesAndNewlines),
            email: email.trimmingCharacters(in: .whitespacesAndNewlines).lowercased(),
            password: password,
            verificationCode: verificationCode,
            displayName: displayName
        ))
        let data = try await sendRaw(
            method: "POST", url: url, body: body,
            contentType: "application/json; charset=utf-8", timeout: 40
        )
        return try decode(AccountSession.self, from: data)
    }

    func accountPairingCode(serverUrl: String, sessionToken: String) async throws -> String {
        struct Body: Encodable { let role: String; let ttlSeconds: Int }
        let url = try endpoint(serverUrl, "/api/v1/accounts/pairing-codes")
        let body = try encoder.encode(Body(role: "phone", ttlSeconds: 600))
        let data = try await sendRaw(
            method: "POST", url: url, body: body,
            contentType: "application/json; charset=utf-8",
            token: sessionToken, timeout: 40
        )
        return try decode(AccountPairingCodeResponse.self, from: data).code
    }

    func pair(serverUrl: String, code: String, deviceName: String, deviceKind: String) async throws -> PairResponse {
        struct Body: Encodable {
            let code: String
            let deviceName: String
            let role: String
            let deviceKind: String
        }
        let url = try endpoint(serverUrl, "/api/v1/pair")
        let body = try encoder.encode(Body(
            code: code.trimmingCharacters(in: .whitespacesAndNewlines).uppercased(),
            deviceName: deviceName.trimmingCharacters(in: .whitespacesAndNewlines),
            role: "phone",
            deviceKind: deviceKind
        ))
        let data = try await sendRaw(
            method: "POST", url: url, body: body,
            contentType: "application/json; charset=utf-8", timeout: 40
        )
        return try decode(PairResponse.self, from: data)
    }

    func logoutAccount(serverUrl: String, sessionToken: String) async {
        guard let url = try? endpoint(serverUrl, "/api/v1/accounts/logout") else { return }
        var request = URLRequest(url: url)
        request.httpMethod = "POST"
        request.httpBody = Data("{}".utf8)
        request.setValue("application/json; charset=utf-8", forHTTPHeaderField: "Content-Type")
        request.setValue("Bearer \(sessionToken)", forHTTPHeaderField: "Authorization")
        request.timeoutInterval = 4
        request.cachePolicy = .reloadIgnoringLocalCacheData
        _ = try? await URLSession.shared.data(for: request)
    }

    // MARK: - Device-authorized endpoints

    func me() async throws -> [String: Any] {
        let data = try await authorized("/api/v1/me")
        return (try? JSONSerialization.jsonObject(with: data) as? [String: Any]) ?? [:]
    }

    func accountProfile() async throws -> AccountProfile {
        let data = try await authorized("/api/v1/accounts/profile")
        return try decode(AccountProfileResponse.self, from: data).profile ?? AccountProfile()
    }

    func updateProfile(nickname: String, avatarId: String?, grade: String?, school: String?) async throws -> AccountProfile {
        struct Body: Encodable {
            let nickname: String
            let avatarId: String?
            let grade: String?
            let school: String?
        }
        let body = try encoder.encode(Body(nickname: nickname, avatarId: avatarId, grade: grade, school: school))
        let data = try await authorized("/api/v1/accounts/profile", method: "PUT", body: body)
        return try decode(AccountProfileResponse.self, from: data).profile ?? AccountProfile()
    }

    func uploadAvatar(_ jpeg: Data) async throws -> AccountProfile {
        let data = try await authorized(
            "/api/v1/accounts/profile/avatar", method: "PUT", body: jpeg, contentType: "image/jpeg"
        )
        return try decode(AccountProfileResponse.self, from: data).profile ?? AccountProfile()
    }

    func removeAvatar() async throws -> AccountProfile {
        let data = try await authorized("/api/v1/accounts/profile/avatar", method: "DELETE")
        return try decode(AccountProfileResponse.self, from: data).profile ?? AccountProfile()
    }

    func avatarImage(assetId: String) async throws -> Data {
        try await authorized(
            "/api/v1/images/\(Self.escapePath(assetId))",
            query: [URLQueryItem(name: "thumbnail", value: "true")]
        )
    }

    func latestBriefing() async throws -> DailyBriefing? {
        let data = try await authorized("/api/v1/briefings/latest")
        return try decode(BriefingResponse.self, from: data).briefing
    }

    func listNotes(query: String = "", contentType: String = "", limit: Int = 50, offset: Int = 0) async throws -> NotesPage {
        var items = [
            URLQueryItem(name: "limit", value: String(limit)),
            URLQueryItem(name: "offset", value: String(offset)),
        ]
        let trimmed = query.trimmingCharacters(in: .whitespacesAndNewlines)
        if !trimmed.isEmpty { items.append(URLQueryItem(name: "q", value: trimmed)) }
        if !contentType.isEmpty { items.append(URLQueryItem(name: "content_type", value: contentType)) }
        let data = try await authorized("/api/v1/notes", query: items)
        return try decode(NotesPage.self, from: data)
    }

    func noteDetail(jobId: String) async throws -> NoteDetail {
        let data = try await authorized("/api/v1/notes/\(Self.escapePath(jobId))")
        return try decode(NoteDetail.self, from: data)
    }

    func listTodos(scope: String = "all") async throws -> TodoPage {
        let data = try await authorized("/api/v1/todos", query: [
            URLQueryItem(name: "scope", value: scope),
            URLQueryItem(name: "limit", value: "200"),
        ])
        return try decode(TodoPage.self, from: data)
    }

    func createTodo(title: String, detail: String = "") async throws -> TodoItem {
        struct Body: Encodable { let title: String; let detail: String }
        let data = try await authorized("/api/v1/todos", method: "POST", body: try encoder.encode(Body(title: title, detail: detail)))
        return try decode(TodoItem.self, from: data)
    }

    func completeTodo(id: String) async throws -> TodoItem {
        let data = try await authorized("/api/v1/todos/\(Self.escapePath(id))/complete", method: "POST")
        return try decode(TodoItem.self, from: data)
    }

    func reopenTodo(id: String) async throws -> TodoItem {
        let data = try await authorized("/api/v1/todos/\(Self.escapePath(id))/reopen", method: "POST")
        return try decode(TodoItem.self, from: data)
    }

    func deleteTodo(id: String) async throws {
        _ = try await authorized("/api/v1/todos/\(Self.escapePath(id))", method: "DELETE")
    }

    // MARK: - Recording upload pipeline

    func createRecording(_ payload: RecordingCreateRequest) async throws -> RecordingCreateResponse {
        let body = try encoder.encode(payload)
        let data = try await authorized("/api/v1/recordings", method: "POST", body: body)
        return try decode(RecordingCreateResponse.self, from: data)
    }

    func recordingChunks(recordingId: String) async throws -> ChunkStatusResponse {
        let data = try await authorized("/api/v1/recordings/\(Self.escapePath(recordingId))/chunks")
        return try decode(ChunkStatusResponse.self, from: data)
    }

    func uploadChunk(recordingId: String, index: Int, data chunk: Data, sha256: String) async throws {
        guard let token = authToken, !token.isEmpty else { throw APIError.unauthorized }
        let url = try endpoint(baseUrl, "/api/v1/recordings/\(Self.escapePath(recordingId))/chunks/\(index)")
        _ = try await sendRaw(
            method: "PUT",
            url: url,
            body: chunk,
            contentType: "application/octet-stream",
            token: token,
            authenticated: true,
            extraHeaders: ["X-Chunk-SHA256": sha256],
            timeout: 120
        )
    }

    func completeRecording(recordingId: String) async throws -> CompleteResponse {
        let data = try await authorized(
            "/api/v1/recordings/\(Self.escapePath(recordingId))/complete", method: "POST"
        )
        return try decode(CompleteResponse.self, from: data)
    }
}

// MARK: - Client-side validation shared by the login form

enum AccountValidation {
    static func isEmail(_ raw: String) -> Bool {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard value.count >= 3, value.count <= 254 else { return false }
        let parts = value.split(separator: "@", omittingEmptySubsequences: false)
        guard parts.count == 2, !parts[0].isEmpty, parts[0].count <= 64 else { return false }
        let domain = parts[1]
        guard domain.contains("."), !domain.hasPrefix("."), !domain.hasSuffix(".") else { return false }
        return !value.contains(where: { $0.isWhitespace })
    }

    static func sanitizeNickname(_ raw: String) -> String? {
        let value = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        if value.isEmpty { return nil }
        if value.count > 32 { return nil }
        if value.unicodeScalars.contains(where: { $0.value < 0x20 || $0.value == 0x7F }) { return nil }
        return value
    }

    static func formatDuration(seconds: Double?) -> String {
        guard let seconds, seconds.isFinite, seconds >= 0 else { return "--:--" }
        let total = Int(seconds.rounded())
        let hours = total / 3600
        let minutes = (total % 3600) / 60
        let secs = total % 60
        if hours > 0 { return String(format: "%d:%02d:%02d", hours, minutes, secs) }
        return String(format: "%02d:%02d", minutes, secs)
    }
}
