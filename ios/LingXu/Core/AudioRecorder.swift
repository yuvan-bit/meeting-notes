import AVFAudio
import Foundation
import Observation

/// Thin AVAudioRecorder wrapper writing mono 16 kHz AAC `.m4a`, matching the
/// format the Android client records and the server accepts.
@Observable
final class AudioRecorder {
    private(set) var isRecording = false
    private(set) var isPaused = false
    private(set) var elapsed: TimeInterval = 0
    var errorMessage: String?

    private var recorder: AVAudioRecorder?
    private var timer: Timer?

    static func requestPermission() async -> Bool {
        await withCheckedContinuation { (continuation: CheckedContinuation<Bool, Never>) in
            AVAudioApplication.requestRecordPermission { granted in
                continuation.resume(returning: granted)
            }
        }
    }

    func start(to url: URL) throws {
        let session = AVAudioSession.sharedInstance()
        // `.playAndRecord` keeps the recording session alive in the background
        // (UIBackgroundModes: audio) and allows Bluetooth headsets.
        try session.setCategory(.playAndRecord, mode: .default, options: [.allowBluetooth, .defaultToSpeaker])
        try session.setActive(true)

        let settings: [String: Any] = [
            AVFormatIDKey: Int(kAudioFormatMPEG4AAC),
            AVSampleRateKey: 16000.0,
            AVNumberOfChannelsKey: 1,
            AVEncoderBitRateKey: 32000,
            AVEncoderAudioQualityKey: AVAudioQuality.medium.rawValue,
        ]
        let newRecorder = try AVAudioRecorder(url: url, settings: settings)
        newRecorder.isMeteringEnabled = false
        guard newRecorder.prepareToRecord(), newRecorder.record() else {
            throw NSError(
                domain: "LingXu.Recorder",
                code: 1,
                userInfo: [NSLocalizedDescriptionKey: "无法开始录音，请检查麦克风是否可用或是否被其他应用占用"]
            )
        }

        recorder = newRecorder
        elapsed = 0
        isRecording = true
        isPaused = false
        errorMessage = nil

        timer?.invalidate()
        let created = Timer(timeInterval: 0.25, repeats: true) { [weak self] _ in
            guard let self, let recorder = self.recorder, self.isRecording else { return }
            self.elapsed = recorder.currentTime
        }
        RunLoop.main.add(created, forMode: .common)
        timer = created
    }

    func pause() {
        guard let recorder, isRecording, !isPaused else { return }
        recorder.pause()
        isPaused = true
    }

    func resume() {
        guard let recorder, isRecording, isPaused else { return }
        recorder.record()
        isPaused = false
    }

    /// Stops recording and returns the captured duration in milliseconds.
    @discardableResult
    func stop() -> Int {
        guard let recorder else { return 0 }
        let milliseconds = Int(recorder.currentTime * 1000)
        recorder.stop()
        self.recorder = nil
        timer?.invalidate()
        timer = nil
        isRecording = false
        isPaused = false
        try? AVAudioSession.sharedInstance().setActive(false, options: .notifyOthersOnDeactivation)
        return milliseconds
    }
}
