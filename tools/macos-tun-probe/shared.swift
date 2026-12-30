import Foundation
@objc protocol ProbeAPI { func whoami(_ reply: @escaping (UInt32, Int32) -> Void) }
let serviceName = "io.weave.probe.service"
