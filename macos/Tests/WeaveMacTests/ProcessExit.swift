import Foundation

extension Process {
    /// `waitUntilExit` can miss the exit and never return when a task's thread calls it.
    func waitForExit(seconds: TimeInterval = 10) {
        let start = Date()
        while isRunning, -start.timeIntervalSinceNow < seconds { Thread.sleep(forTimeInterval: 0.005) }
    }
}
