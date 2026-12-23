import Foundation
import Network

/// The port MyClip listens on while it is open on a phone that isn't paired.
private let phonePort: UInt16 = 3030

/// Offers to pair with your phones, so nothing has to be scanned.
@MainActor
final class Offer {
    private struct Message: Encodable {
        let type = "offer"
        let name, code, number: String
        let port: UInt16
    }

    private let line: Data
    private var task: Task<Void, Never>?

    /// Repeats until cancelled, because the app may not be open on the phone yet.
    init(name: String, port: UInt16, code: String, number: String) {
        line = ((try? JSONEncoder().encode(Message(name: name, code: code, number: number, port: port))) ?? Data()) + Data("\n".utf8)
        task = Task { [line] in
            while !Task.isCancelled {
                for phone in await Self.phones() { Self.send(line, to: phone) }
                try? await Task.sleep(for: .seconds(2))
            }
        }
    }

    func cancel() { task?.cancel() }

    private static func send(_ line: Data, to phone: NWEndpoint) {
        let link = NWConnection(to: phone, using: .tcp)
        link.start(queue: .main)
        link.send(content: line, contentContext: .finalMessage, isComplete: true, completion: .contentProcessed { _ in })
        // Long enough to wake a relayed connection. Phones that aren't listening refuse at once.
        DispatchQueue.main.asyncAfter(deadline: .now() + 5) { link.cancel() }
    }

    /// Android devices signed in to the same Tailscale account as this Mac, and online.
    private static func phones() async -> [NWEndpoint] {
        if let test = ProcessInfo.processInfo.environment["MYCLIP_PHONE"].flatMap(UInt16.init) {
            return [.hostPort(host: "127.0.0.1", port: .init(rawValue: test)!)]
        }
        struct Status: Decodable {
            struct Node: Decodable {
                let OS: String
                let UserID: Int
                let Online: Bool
                let TailscaleIPs: [String]?
            }
            let `Self`: Node
            let Peer: [String: Node]?
        }
        return await Task.detached {
            guard let data = tailscale("status", "--json"), let status = try? JSONDecoder().decode(Status.self, from: data)
            else { return [] }
            return (status.Peer ?? [:]).values
                .filter { $0.OS == "android" && $0.Online && $0.UserID == status.`Self`.UserID }
                .compactMap { $0.TailscaleIPs?.lazy.compactMap { IPv4Address($0) }.first }
                .map { .hostPort(host: .ipv4($0), port: .init(rawValue: phonePort)!) }
        }.value
    }
}

private func tailscale(_ arguments: String...) -> Data? {
    let places = [
        "/Applications/Tailscale.app/Contents/MacOS/Tailscale", "/opt/homebrew/bin/tailscale", "/usr/local/bin/tailscale",
    ]
    guard let path = places.first(where: FileManager.default.isExecutableFile) else { return nil }
    let process = Process(), pipe = Pipe()
    process.executableURL = URL(filePath: path)
    process.arguments = arguments
    // The app doubles as the command line tool.
    process.environment = ProcessInfo.processInfo.environment.merging(["TAILSCALE_BE_CLI": "1"]) { $1 }
    process.standardOutput = pipe
    process.standardError = FileHandle.nullDevice
    process.standardInput = FileHandle.nullDevice
    do { try process.run() } catch { return nil }
    DispatchQueue.global().asyncAfter(deadline: .now() + 5) { if process.isRunning { process.terminate() } }
    let data = try? pipe.fileHandleForReading.readToEnd()
    process.waitUntilExit()
    return process.terminationStatus == 0 ? data : nil
}
