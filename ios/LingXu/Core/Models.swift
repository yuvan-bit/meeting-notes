import Foundation

// Models mirror the FastAPI responses. The decoder/encoder use `.convertFromSnakeCase`
// / `.convertToSnakeCase`, so Swift properties stay camelCase.
// Unknown JSON keys are ignored by Codable, which keeps the iPhone client tolerant of
// newer server fields.

// MARK: - Account & pairing

struct PairResponse: Codable {
    let deviceId: String
    let token: String
    let role: String
    let deviceKind: String?
    let digestEnabled: Bool?
    let userId: String
}

struct AccountUser: Codable, Identifiable {
    let id: String
    let email: String?
    let displayName: String?
}

struct AccountSession: Codable {
    let user: AccountUser
    let token: String
    let expiresAt: String?
}

struct AccountPairingCodeResponse: Codable {
    let code: String
    let role: String?
    let expiresAt: String?
}

struct AccountProfile: Codable {
    var userId: String? = nil
    var email: String? = nil
    var nickname: String? = nil
    var avatarId: String? = nil
    var grade: String? = nil
    var school: String? = nil
    var avatarAssetId: String? = nil
    var updatedAt: String? = nil
}

struct AccountProfileResponse: Codable {
    let profile: AccountProfile?
}

// MARK: - Recordings

struct RecordingCreateRequest: Encodable {
    let title: String
    let contentType: String
    let filename: String
    let sizeBytes: Int64
    let sha256: String
    let durationS: Double?
    let clientUploadId: String
}

struct RecordingCreateResponse: Codable {
    let recordingId: String
    let chunkSize: Int
    let totalChunks: Int
    let status: String
}

struct ChunkStatusResponse: Codable {
    let recordingId: String?
    let status: String?
    let chunkSize: Int?
    let totalChunks: Int?
    let uploaded: [Int]?
    let missing: [Int]?
}

struct CompleteResponse: Codable {
    let recordingId: String
    let jobId: String
    let status: String
    let noteId: String?
}

// MARK: - Notes

struct NoteFileItem: Codable, Identifiable {
    let name: String
    let sizeBytes: Int?
    let url: String?
    var id: String { name }
}

struct NoteItem: Codable, Identifiable {
    let jobId: String
    let recordingId: String
    let title: String?
    let contentType: String?
    let topic: String?
    let summary: String?
    let createdAt: String?
    let durationS: Double?
    let pinned: Bool?
    let audioAvailable: Bool?
    let files: [NoteFileItem]?
    let summaryStatus: String?
    let updatedAt: String?

    var id: String { jobId }
}

struct NotesPage: Codable {
    let items: [NoteItem]
    let total: Int
    let limit: Int?
    let offset: Int?
}

struct NoteDetail: Codable {
    let jobId: String
    let recordingId: String
    let title: String?
    let contentType: String?
    let topic: String?
    let summary: String?
    let createdAt: String?
    let durationS: Double?
    let pinned: Bool?
    let audioAvailable: Bool?
    let files: [NoteFileItem]?
    let summaryStatus: String?
    let updatedAt: String?
    let minutesMarkdown: String?

    var id: String { jobId }
}

// MARK: - Todos

struct TodoItem: Codable, Identifiable {
    let id: String
    let title: String
    let detail: String?
    let status: String?
    let forMe: Bool?
    let dueAt: String?
    let dueDate: String?
    let dueText: String?
    let createdAt: String?
    let updatedAt: String?
    let completedAt: String?
    let sourceTitle: String?
    let priority: String?

    var isDone: Bool { status == "done" }
}

struct TodoPage: Codable {
    let items: [TodoItem]
    let serverTime: String?
    let nextCursor: String?
}

// MARK: - Daily briefing

struct BriefingItem: Codable, Identifiable {
    let title: String?
    let summary: String?
    let source: String?
    let url: String?

    var id: String { (url ?? "") + "|" + (title ?? "") }
}

struct BriefingSection: Codable, Identifiable {
    let key: String?
    let title: String?
    let items: [BriefingItem]?

    var id: String { key ?? title ?? "section" }
}

struct DailyBriefing: Codable {
    let id: String?
    let date: String?
    let headline: String?
    let overview: String?
    let keyPoints: [String]?
    let sections: [BriefingSection]?
    let itemCount: Int?
    let sourceCount: Int?
    let generatedAt: String?
}

struct BriefingResponse: Codable {
    let briefing: DailyBriefing?
}
