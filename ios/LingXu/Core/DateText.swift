import Foundation

/// Formats ISO-8601 timestamps returned by the server (for example
/// "2026-12-22T05:13:06.198174Z") into short local labels.
enum ISODateText {
    private static let withFraction: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime, .withFractionalSeconds]
        return formatter
    }()

    private static let plain: ISO8601DateFormatter = {
        let formatter = ISO8601DateFormatter()
        formatter.formatOptions = [.withInternetDateTime]
        return formatter
    }()

    private static let output: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "zh_CN")
        formatter.dateFormat = "M月d日 HH:mm"
        return formatter
    }()

    static func parse(_ iso: String?) -> Date? {
        guard let iso, !iso.isEmpty else { return nil }
        return withFraction.date(from: iso) ?? plain.date(from: iso)
    }

    /// Returns an empty string for unparseable values instead of raw timestamps.
    static func short(_ iso: String?) -> String {
        guard let date = parse(iso) else { return "" }
        return output.string(from: date)
    }
}
