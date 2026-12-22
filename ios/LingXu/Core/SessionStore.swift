import Foundation
import Observation

/// Persists the device credential (Keychain) and non-secret pairing metadata (UserDefaults).
@MainActor
@Observable
final class SessionStore {
    private static let tokenAccount = "device_token"
    private static let deviceIdKey = "lingxu.deviceId"
    private static let deviceNameKey = "lingxu.deviceName"
    private static let userIdKey = "lingxu.userId"
    private static let serverUrlKey = "lingxu.serverUrl"

    private let defaults = UserDefaults.standard

    private(set) var token: String = ""
    private(set) var deviceId: String = ""
    private(set) var deviceName: String = ""
    private(set) var userId: String = ""
    private(set) var serverUrl: String = APIClient.defaultServerUrl

    var isPaired: Bool { !token.isEmpty && !deviceId.isEmpty }

    init() {
        token = KeychainStore.read(account: Self.tokenAccount) ?? ""
        deviceId = defaults.string(forKey: Self.deviceIdKey) ?? ""
        deviceName = defaults.string(forKey: Self.deviceNameKey) ?? ""
        userId = defaults.string(forKey: Self.userIdKey) ?? ""
        let stored = defaults.string(forKey: Self.serverUrlKey) ?? ""
        serverUrl = stored.isEmpty ? APIClient.defaultServerUrl : stored
    }

    func save(serverUrl: String, pair: PairResponse, deviceName: String) {
        let normalized = APIClient.normalizeServerUrl(serverUrl)
        self.serverUrl = normalized
        token = pair.token
        deviceId = pair.deviceId
        self.deviceName = deviceName
        userId = pair.userId

        KeychainStore.save(pair.token, account: Self.tokenAccount)
        defaults.set(pair.deviceId, forKey: Self.deviceIdKey)
        defaults.set(deviceName, forKey: Self.deviceNameKey)
        defaults.set(pair.userId, forKey: Self.userIdKey)
        defaults.set(normalized, forKey: Self.serverUrlKey)
    }

    /// Clears credentials but keeps the chosen server and local recordings.
    func clear() {
        token = ""
        deviceId = ""
        deviceName = ""
        userId = ""
        KeychainStore.delete(account: Self.tokenAccount)
        defaults.removeObject(forKey: Self.deviceIdKey)
        defaults.removeObject(forKey: Self.deviceNameKey)
        defaults.removeObject(forKey: Self.userIdKey)
    }
}
