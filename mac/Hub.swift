import AppKit
import CryptoKit
import Network

let port: UInt16 = 3029

/// A paired phone. The Mac itself is not stored here.
struct Phone: Codable {
    let id: String
    var name: String
    var tokenHash: String
    var enabled = true
    /// Clips from before a phone was switched on are not sent to it.
    var enabledAt = Date.now
}

/// What both apps show in the device list.
struct Device: Codable, Identifiable {
    let id, name, kind: String
    let enabled, online: Bool
}

private struct Saved: Codable {
    var id = UUID().uuidString
    var enabled = true
    var phones: [Phone] = []
}

/// Messages from a phone. Clips arrive separately as binary messages.
private struct Message: Decodable {
    let type: String
    let id, name, token, code, clip: String?
    let enabled: Bool?
    let age: Double?
}

/// Precedes the content of a binary message.
private struct Header: Codable {
    let clip, mime: String
    /// Milliseconds since it was copied. Ages stay correct when the two clocks disagree.
    let age: Double
    var from: String?
    /// Set for a one-time code.
    var code: Bool?
}

/// Accepts phones over Tailscale and passes clips between them and the Mac.
@MainActor
final class Hub: ObservableObject {
    @Published private(set) var devices: [Device] = []
    @Published private(set) var address: String?
    @Published private(set) var last: (text: String, time: Date)?
    @Published private(set) var pairing: String?
    /// Shown here and on the phone, so you can tell this Mac's offer from another device's.
    @Published private(set) var number: String?
    @Published private(set) var canRead = true

    private let clipboard: Clipboard
    private let popover = CodePopover()
    private let file: URL
    private let host: String?
    private let port: UInt16
    private var saved: Saved
    private var latest: Clip?
    private var links: [String: NWConnection] = [:]
    private var listener: NWListener?
    private var code: String?
    private var codeExpiry = Date.distantPast
    private var offer: Offer?
    private let macName = Host.current().localizedName ?? "Mac"

    /// The environment variables let the tests run a separate copy without touching the real clipboard.
    init() {
        let env = ProcessInfo.processInfo.environment
        host = env["MYCLIP_HOST"]
        port = env["MYCLIP_PORT"].flatMap(UInt16.init) ?? MyClip.port
        let folder = env["MYCLIP_HOME"].map { URL(filePath: $0) }
            ?? URL.applicationSupportDirectory.appending(path: "MyClip")
        try? FileManager.default.createDirectory(
            at: folder, withIntermediateDirectories: true, attributes: [.posixPermissions: 0o700])
        file = folder.appending(path: "devices.json")
        saved = (try? JSONDecoder().decode(Saved.self, from: Data(contentsOf: file))) ?? Saved()
        clipboard = Clipboard(
            board: env["MYCLIP_PASTEBOARD"].map { NSPasteboard(name: .init($0)) } ?? .general,
            defaults: env["MYCLIP_HOME"].flatMap { _ in UserDefaults(suiteName: "com.kalenwallin.myclip.test") }
                ?? .standard)
        code = env["MYCLIP_CODE"]
        save()
        if let code {
            codeExpiry = .distantFuture
            if env["MYCLIP_PHONE"] != nil { startOffer(code) }
        }
        clipboard.onCopy = { [weak self] mime, data, copied in
            guard let self, self.saved.enabled else { return }
            _ = self.submit(Clip(mime: mime, data: data, copied: copied, origin: self.saved.id))
        }
        refresh()
        // Tailscale can start after MyClip, or change address.
        let timer = Timer(timeInterval: 5, repeats: true) { [weak self] _ in
            MainActor.assumeIsolated { self?.refresh() }
        }
        RunLoop.main.add(timer, forMode: .common)
    }

    // MARK: Devices

    var enabled: Bool { saved.enabled }

    func setEnabled(_ id: String, _ enabled: Bool) {
        if id == saved.id {
            saved.enabled = enabled
        } else if let i = saved.phones.firstIndex(where: { $0.id == id }), saved.phones[i].enabled != enabled {
            saved.phones[i].enabled = enabled
            if enabled { saved.phones[i].enabledAt = .now }
        }
        save()
        announce()
    }

    func remove(_ id: String) {
        saved.phones.removeAll { $0.id == id }
        save()
        if let link = links.removeValue(forKey: id) { deny(link) }
        announce()
    }

    private func save() {
        do {
            try JSONEncoder().encode(saved).write(to: file, options: .atomic)
            try FileManager.default.setAttributes([.posixPermissions: 0o600], ofItemAtPath: file.path)
        } catch { NSLog("Could not save devices: \(error)") }
        devices = [Device(id: saved.id, name: macName, kind: "mac", enabled: saved.enabled, online: true)]
            + saved.phones.map {
                Device(id: $0.id, name: $0.name, kind: "android", enabled: $0.enabled, online: links[$0.id] != nil)
            }
    }

    /// Updates the list here and on every phone.
    private func announce() {
        save()
        struct List: Encodable { let type = "devices"; let devices: [Device] }
        for link in links.values { send(link, List(devices: devices)) }
    }

    // MARK: Pairing

    /// Makes a link that pairs one phone within ten minutes.
    func startPairing() {
        guard let address else { return }
        let code = random()
        self.code = code
        codeExpiry = .now + 600
        pairing = "myclip://pair?host=\(address)&port=\(port)&code=\(code)"
        startOffer(code)
    }

    private func startOffer(_ code: String) {
        let number = String(format: "%04d", Int.random(in: 0...9999))
        self.number = number
        offer?.cancel()
        offer = Offer(name: macName, port: port, code: code, number: number)
    }

    func stopPairing() {
        code = nil
        pairing = nil
        number = nil
        offer?.cancel()
        offer = nil
    }

    private func random() -> String {
        SymmetricKey(size: .bits256).withUnsafeBytes { Data($0) }.base64EncodedString()
            .replacingOccurrences(of: "+", with: "-").replacingOccurrences(of: "/", with: "_")
            .replacingOccurrences(of: "=", with: "")
    }

    private func hash(_ token: String) -> String {
        SHA256.hash(data: Data(token.utf8)).map { String(format: "%02x", $0) }.joined()
    }

    // MARK: Clips

    /// Sends a clip everywhere it belongs. Returns false if something newer was already copied.
    private func submit(_ clip: Clip) -> Bool {
        if let latest, clip.copied <= latest.copied { return false }
        // The Mac's clipboard counts even if its content is never synced, such as a password.
        if saved.enabled, clip.origin != saved.id, clip.copied <= clipboard.changedAt { return false }
        latest = clip
        if saved.enabled, clip.origin != saved.id { clipboard.write(clip) }
        for phone in saved.phones where phone.enabled && phone.id != clip.origin {
            if let link = links[phone.id] { send(link, clip) }
        }
        let name = devices.first { $0.id == clip.origin }?.name ?? "another device"
        last = ("\(clip.isCode ? "Code" : clip.isImage ? "Image" : "Text") from \(name)", .now)
        if clip.isCode, saved.enabled { popover.show(String(decoding: clip.data, as: UTF8.self), from: name) }
        return true
    }

    // MARK: Connections

    private func refresh() {
        if canRead != clipboard.canRead { canRead = clipboard.canRead }
        if codeExpiry < .now, pairing != nil { stopPairing() }
        let found = host ?? tailscaleAddress()
        guard found != address || listener == nil else { return }
        listener?.cancel()
        listener = nil
        address = found
        guard let found else { return }

        let tcp = NWProtocolTCP.Options()
        tcp.noDelay = true
        // Frees phones that vanished. Slow on purpose, because each probe wakes a sleeping phone.
        tcp.enableKeepalive = true
        tcp.keepaliveIdle = 240
        let socket = NWProtocolWebSocket.Options()
        socket.autoReplyPing = true
        socket.maximumMessageSize = 16 * 1024 * 1024
        let parameters = NWParameters(tls: nil, tcp: tcp)
        parameters.defaultProtocolStack.applicationProtocols.insert(socket, at: 0)
        parameters.allowLocalEndpointReuse = true
        // Only the Tailscale address listens. Other networks can't reach it.
        parameters.requiredLocalEndpoint = .hostPort(host: .init(found), port: .init(rawValue: port)!)
        guard let listener = try? NWListener(using: parameters) else { return }
        listener.stateUpdateHandler = { [weak self, weak listener] state in
            MainActor.assumeIsolated {
                guard case .failed(let error) = state else { return }
                NSLog("Listener failed: \(error)")
                listener?.cancel()
                if self?.listener === listener { self?.listener = nil }
            }
        }
        listener.newConnectionHandler = { [weak self] link in MainActor.assumeIsolated { self?.accept(link) } }
        listener.start(queue: .main)
        self.listener = listener
    }

    private func accept(_ link: NWConnection) {
        guard host != nil || isTailscale(link.endpoint) else { return link.cancel() }
        link.stateUpdateHandler = { [weak self, weak link] state in
            MainActor.assumeIsolated {
                guard let link else { return }
                switch state {
                case .failed, .cancelled: self?.closed(link)
                default: break
                }
            }
        }
        link.start(queue: .main)
        receive(link, from: nil)
        // Drop anything that connects without identifying itself.
        DispatchQueue.main.asyncAfter(deadline: .now() + 10) { [weak self] in
            MainActor.assumeIsolated {
                if self?.links.values.contains(where: { $0 === link }) != true { link.cancel() }
            }
        }
    }

    private func closed(_ link: NWConnection) {
        guard let id = links.first(where: { $0.value === link })?.key else { return }
        links[id] = nil
        announce()
    }

    private func receive(_ link: NWConnection, from id: String?) {
        link.receiveMessage { [weak self] data, context, _, error in
            MainActor.assumeIsolated {
                guard let self else { return }
                let kind = (context?.protocolMetadata(definition: NWProtocolWebSocket.definition)
                    as? NWProtocolWebSocket.Metadata)?.opcode
                guard error == nil, let kind, kind != .close else {
                    link.cancel()
                    return self.closed(link)
                }
                var id = id
                if let data {
                    if let known = id {
                        // A newer connection replaced this one, or the phone was removed.
                        guard self.links[known] === link else { return link.cancel() }
                        self.handle(data, binary: kind == .binary, from: known, on: link)
                    } else {
                        id = self.greet(data, on: link)
                        if id == nil { return self.deny(link) }
                    }
                }
                self.receive(link, from: id)
            }
        }
    }

    /// Checks the first message. Returns the phone's ID if it may connect.
    private func greet(_ data: Data, on link: NWConnection) -> String? {
        guard data.count < 4096, let hello = try? JSONDecoder().decode(Message.self, from: data),
            hello.type == "hello", let id = hello.id, !id.isEmpty, id != saved.id
        else { return nil }
        struct Welcome: Encodable { let type = "welcome"; let token: String? }
        var issued: String?
        if let given = hello.code {
            guard let code, codeExpiry > .now, hash(given) == hash(code) else { return nil }
            let token = random()
            issued = token
            saved.phones.removeAll { $0.id == id }
            saved.phones.append(Phone(id: id, name: String((hello.name ?? "Phone").prefix(60)), tokenHash: hash(token)))
            if host == nil { stopPairing() }
        }
        guard let i = saved.phones.firstIndex(where: { $0.id == id }) else { return nil }
        if issued == nil {
            guard let token = hello.token, hash(token) == saved.phones[i].tokenHash else { return nil }
            if let name = hello.name { saved.phones[i].name = String(name.prefix(60)) }
        }
        // Set when the phone was switched on or off while disconnected.
        if let enabled = hello.enabled, enabled != saved.phones[i].enabled {
            saved.phones[i].enabled = enabled
            if enabled { saved.phones[i].enabledAt = .now }
        }
        let old = links.updateValue(link, forKey: id)
        old?.cancel()
        send(link, Welcome(token: issued))
        announce()

        // Catch the phone up, unless it has this clip or copied something since.
        let phone = saved.phones[i]
        if let latest, phone.enabled, latest.origin != id, latest.id != hello.clip, latest.copied > phone.enabledAt,
            hello.age.map({ latest.copied > .now - $0 / 1000 }) ?? true
        {
            send(link, latest)
        }
        return id
    }

    private func handle(_ data: Data, binary: Bool, from id: String, on link: NWConnection) {
        guard binary else {
            guard let message = try? JSONDecoder().decode(Message.self, from: data) else { return }
            if message.type == "toggle", let target = message.id, let enabled = message.enabled {
                setEnabled(target, enabled)
            }
            return
        }
        guard let (header, content) = unpack(data), content.count <= clipLimit,
            header.mime == "text/plain" || header.mime.hasPrefix("image/"), header.age.isFinite
        else { return }
        struct Receipt: Encodable { let type = "receipt"; let clip: String }
        if saved.phones.first(where: { $0.id == id })?.enabled == true {
            _ = submit(Clip(
                id: header.clip, mime: header.mime, data: content, copied: .now - max(0, header.age) / 1000, origin: id,
                isCode: header.code == true && header.mime == "text/plain" && content.count <= 20))
        }
        // The phone keeps a clip until it is received, then forgets it even if something newer won.
        send(link, Receipt(clip: header.clip))
    }

    /// A 4-byte length, the header as JSON, then the content.
    private func unpack(_ data: Data) -> (Header, Data)? {
        guard data.count > 4 else { return nil }
        let length = data.prefix(4).reduce(0) { $0 << 8 | Int($1) }
        guard length < 4096, data.count >= 4 + length,
            let header = try? JSONDecoder().decode(Header.self, from: data.dropFirst(4).prefix(length))
        else { return nil }
        return (header, Data(data.dropFirst(4 + length)))
    }

    private func send(_ link: NWConnection, _ clip: Clip) {
        let name = devices.first { $0.id == clip.origin }?.name
        let header = Header(
            clip: clip.id, mime: clip.mime, age: max(0, Date.now.timeIntervalSince(clip.copied) * 1000), from: name,
            code: clip.isCode ? true : nil)
        guard let json = try? JSONEncoder().encode(header) else { return }
        var data = withUnsafeBytes(of: UInt32(json.count).bigEndian) { Data($0) }
        data.append(json)
        data.append(clip.data)
        send(link, data, .binary)
    }

    private func send(_ link: NWConnection, _ message: some Encodable) {
        if let data = try? JSONEncoder().encode(message) { send(link, data, .text) }
    }

    private func send(_ link: NWConnection, _ data: Data, _ kind: NWProtocolWebSocket.Opcode, close: Bool = false) {
        let context = NWConnection.ContentContext(
            identifier: "message", metadata: [NWProtocolWebSocket.Metadata(opcode: kind)])
        link.send(content: data, contentContext: context, completion: .contentProcessed { error in
            if close || error != nil { link.cancel() }
        })
    }

    /// Tells a phone it is not paired, so it stops retrying.
    private func deny(_ link: NWConnection) { send(link, Data(#"{"type":"denied"}"#.utf8), .text, close: true) }
}

/// Tailscale gives every device an address in 100.64.0.0/10.
private func isTailscale(_ address: UInt32) -> Bool { address >> 22 == (100 << 2 | 64 >> 6) }

private func isTailscale(_ endpoint: NWEndpoint) -> Bool {
    guard case .hostPort(.ipv4(let ip), _) = endpoint else { return false }
    return isTailscale(ip.rawValue.reduce(UInt32(0)) { $0 << 8 | UInt32($1) })
}

/// The Mac's address on the tailnet, or nil while Tailscale is off.
private func tailscaleAddress() -> String? {
    var list: UnsafeMutablePointer<ifaddrs>?
    guard getifaddrs(&list) == 0 else { return nil }
    defer { freeifaddrs(list) }
    for entry in sequence(first: list, next: { $0?.pointee.ifa_next }).compactMap({ $0?.pointee }) {
        // Tailscale's interface is a tunnel. Some internet providers use the same addresses elsewhere.
        guard let address = entry.ifa_addr, address.pointee.sa_family == UInt8(AF_INET),
            String(cString: entry.ifa_name).hasPrefix("utun")
        else { continue }
        let ip = address.withMemoryRebound(to: sockaddr_in.self, capacity: 1) { $0.pointee.sin_addr }
        if isTailscale(UInt32(bigEndian: ip.s_addr)) { return String(cString: inet_ntoa(ip)) }
    }
    return nil
}
