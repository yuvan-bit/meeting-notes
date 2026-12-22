import Observation
import SwiftUI
import UIKit

enum AppTab: Hashable {
    case today
    case record
    case notes
    case todos
    case profile
}

/// App-wide state: session, API credentials, cached profile/avatar and the upload queue.
@MainActor
@Observable
final class AppModel {
    let session = SessionStore()
    let api: APIClient
    let recordings: LocalRecordingStore
    let uploader: UploadManager

    var profile: AccountProfile?
    var avatarImage: UIImage?
    /// Shown on the login screen after an expired credential or manual sign-out.
    var notice: String?
    var tab: AppTab = .today

    private var loadedAvatarAssetId: String?
    private static let profileCacheKey = "lingxu.profile.cache"

    init() {
        let client = APIClient()
        let store = LocalRecordingStore()
        api = client
        recordings = store
        uploader = UploadManager(api: client, store: store)
        client.onUnauthorized = { [weak self] in
            Task { @MainActor in self?.handleUnauthorized() }
        }
        applySession()
        if session.isPaired,
           let data = UserDefaults.standard.data(forKey: Self.profileCacheKey),
           let cached = try? JSONDecoder().decode(AccountProfile.self, from: data) {
            profile = cached
        }
    }

    // MARK: - Session wiring

    func applySession() {
        api.authToken = session.token
        api.baseUrl = APIClient.normalizeServerUrl(session.serverUrl)
    }

    var nickname: String {
        let name = profile?.nickname?.trimmingCharacters(in: .whitespacesAndNewlines) ?? ""
        if !name.isEmpty { return name }
        return session.deviceName.isEmpty ? "聆友" : session.deviceName
    }

    var avatarInitial: String {
        String(nickname.prefix(1))
    }

    // MARK: - Sign in / pairing

    func loginAndPair(serverUrl: String, email: String, password: String, deviceName: String, deviceKind: String) async throws {
        let base = APIClient.normalizeServerUrl(serverUrl)
        if let problem = APIClient.validateServerUrl(base) {
            throw APIError.message(problem, status: 0)
        }
        let account = try await api.login(serverUrl: base, email: email, password: password)
        try await completePairing(serverUrl: base, account: account, deviceName: deviceName, deviceKind: deviceKind)
    }

    func registerAndPair(
        serverUrl: String,
        inviteCode: String,
        email: String,
        password: String,
        verificationCode: String,
        displayName: String,
        deviceName: String,
        deviceKind: String
    ) async throws {
        let base = APIClient.normalizeServerUrl(serverUrl)
        if let problem = APIClient.validateServerUrl(base) {
            throw APIError.message(problem, status: 0)
        }
        let account = try await api.registerAccount(
            serverUrl: base,
            inviteCode: inviteCode,
            email: email,
            password: password,
            verificationCode: verificationCode,
            displayName: displayName
        )
        do {
            try await completePairing(serverUrl: base, account: account, deviceName: deviceName, deviceKind: deviceKind)
        } catch {
            throw APIError.message("账号已创建，请登录后重试连接。\(error.friendlyMessage)", status: 0)
        }
    }

    private func completePairing(serverUrl: String, account: AccountSession, deviceName: String, deviceKind: String) async throws {
        var paired: PairResponse?
        var failure: Error?
        do {
            let code = try await api.accountPairingCode(serverUrl: serverUrl, sessionToken: account.token)
            let result = try await api.pair(serverUrl: serverUrl, code: code, deviceName: deviceName, deviceKind: deviceKind)
            guard result.userId == account.user.id else {
                throw APIError.message("服务器返回的账号身份不一致，请重新连接", status: 0)
            }
            paired = result
        } catch {
            failure = error
        }
        // The short-lived account session always ends, whether pairing worked or not.
        await api.logoutAccount(serverUrl: serverUrl, sessionToken: account.token)
        if let failure { throw failure }
        guard let pair = paired else { throw APIError.message("连接失败，请稍后再试", status: 0) }

        session.save(serverUrl: serverUrl, pair: pair, deviceName: deviceName)
        applySession()
        notice = nil
        profile = nil
        avatarImage = nil
        loadedAvatarAssetId = nil
        UserDefaults.standard.removeObject(forKey: Self.profileCacheKey)
        await bootstrap()
    }

    // MARK: - Post-pairing bootstrap

    func bootstrap() async {
        guard session.isPaired else { return }
        await refreshProfile()
        uploader.resumePending()
    }

    func refreshProfile() async {
        guard session.isPaired else { return }
        do {
            let fetched = try await api.accountProfile()
            profile = fetched
            saveProfileCache()
            await loadAvatar(assetId: fetched.avatarAssetId, force: false)
        } catch {
            if loadedAvatarAssetId == nil, let id = profile?.avatarAssetId {
                await loadAvatar(assetId: id, force: true)
            }
        }
    }

    func loadAvatar(assetId: String?, force: Bool) async {
        guard session.isPaired else { return }
        guard let id = assetId, !id.isEmpty else {
            avatarImage = nil
            loadedAvatarAssetId = nil
            return
        }
        if !force, loadedAvatarAssetId == id, avatarImage != nil { return }
        do {
            let data = try await api.avatarImage(assetId: id)
            if let image = UIImage(data: data) {
                avatarImage = image
                loadedAvatarAssetId = id
            }
        } catch {
            // Offline: keep the avatar currently in memory.
        }
    }

    func uploadAvatar(_ jpeg: Data) async throws {
        let updated = try await api.uploadAvatar(jpeg)
        profile = updated
        saveProfileCache()
        if let image = UIImage(data: jpeg) {
            avatarImage = image
            loadedAvatarAssetId = updated.avatarAssetId
        } else {
            await loadAvatar(assetId: updated.avatarAssetId, force: true)
        }
    }

    func saveNickname(_ raw: String) async throws {
        guard let name = AccountValidation.sanitizeNickname(raw) else {
            throw APIError.message("昵称需为 1–32 个字符且不含控制字符", status: 0)
        }
        let updated = try await api.updateProfile(
            nickname: name,
            avatarId: profile?.avatarId,
            grade: profile?.grade,
            school: profile?.school
        )
        profile = updated
        saveProfileCache()
        await loadAvatar(assetId: updated.avatarAssetId, force: false)
    }

    // MARK: - Sign out

    func signOut() {
        session.clear()
        applySession()
        profile = nil
        avatarImage = nil
        loadedAvatarAssetId = nil
        UserDefaults.standard.removeObject(forKey: Self.profileCacheKey)
        notice = nil
        tab = .today
    }

    private func handleUnauthorized() {
        guard session.isPaired else { return }
        signOut()
        notice = "连接凭据已失效，请重新登录"
    }

    private func saveProfileCache() {
        guard let profile, let data = try? JSONEncoder().encode(profile) else { return }
        UserDefaults.standard.set(data, forKey: Self.profileCacheKey)
    }
}
