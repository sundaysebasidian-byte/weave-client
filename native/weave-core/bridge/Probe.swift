import Darwin
import Dispatch

func apply(_ text: String) -> Int32 {
    Array(text.utf8).withUnsafeBufferPointer {
        weave_lab_apply($0.baseAddress, $0.count)
    }
}

let port = apply("MATCH,REJECT")
precondition(port > 0 && apply("DST-PORT,\(port),DIRECT\nMATCH,REJECT") == port)
let fd = socket(AF_INET, SOCK_STREAM, 0)
precondition(fd >= 0)
var address = sockaddr_in()
address.sin_len = UInt8(MemoryLayout<sockaddr_in>.size)
address.sin_family = sa_family_t(AF_INET)
address.sin_addr.s_addr = inet_addr("127.0.0.1")
address.sin_port = UInt16(port).bigEndian
let connected = withUnsafePointer(to: &address) { ptr in
    ptr.withMemoryRebound(to: sockaddr.self, capacity: 1) {
        Darwin.connect(fd, $0, socklen_t(MemoryLayout<sockaddr_in>.size))
    }
}
precondition(connected == 0)
var timeout = timeval(tv_sec: 5, tv_usec: 0)
precondition(setsockopt(fd, SOL_SOCKET, SO_RCVTIMEO, &timeout, socklen_t(MemoryLayout<timeval>.size)) == 0)
let request = "CONNECT 127.0.0.1:\(port) HTTP/1.1\r\n\r\n"
func exchange(_ message: String, finish: Bool) {
    precondition(request.withCString { Darwin.write(fd, $0, request.utf8.count) } == request.utf8.count)
    if finish { precondition(shutdown(fd, SHUT_WR) == 0) }
    let expected = Array(message.utf8)
    var response = [UInt8](repeating: 0, count: expected.count)
    precondition(recv(fd, &response, expected.count, MSG_WAITALL) == expected.count)
    precondition(response == expected)
}
exchange("HTTP/1.1 200 Connection Established\r\n\r\n", finish: false)
precondition(apply("MATCH,REJECT") == port && apply("MATCH,unknown") == -1)
exchange("HTTP/1.1 403 Forbidden\r\n\r\n", finish: true)
var last: UInt8 = 0
precondition(recv(fd, &last, 1, 0) == 0)
close(fd)
precondition(weave_lab_stop() == 0)
print("BRIDGE Swift OK")
if CommandLine.arguments.count == 3 {
    DispatchQueue.global().async {
        try! probeTLS(UInt16(CommandLine.arguments[1])!, ca: CommandLine.arguments[2])
        exit(0)
    }
    dispatchMain()
}
