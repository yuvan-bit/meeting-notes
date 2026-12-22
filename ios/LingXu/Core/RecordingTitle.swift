import Foundation

/// Deterministic default title for recordings the user did not name.
/// The Android app also appends a timetable course name; the iPhone client
/// currently stops at the timestamp until a timetable source exists on iOS.
enum RecordingTitle {
    private static let formatter: DateFormatter = {
        let formatter = DateFormatter()
        formatter.locale = Locale(identifier: "en_US_POSIX")
        formatter.dateFormat = "yyyy-MM-dd HH:mm"
        return formatter
    }()

    static func auto(for date: Date = Date()) -> String {
        formatter.string(from: date)
    }
}
