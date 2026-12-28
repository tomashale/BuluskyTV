import Foundation
import Network

#if canImport(Darwin)
import Darwin
#endif

/// LAN-only sync payload: subscriptions + liked channel keys. No cloud, no account.
public struct LanSyncPayload: Codable {
    public var token: String
    public var subscriptions: [SubscriptionRefreshState]
    public var favoriteKeys: [String]

    public init(token: String, subscriptions: [SubscriptionRefreshState], favoriteKeys: [String]) {
        self.token = token
        self.subscriptions = subscriptions
        self.favoriteKeys = favoriteKeys
    }
}

public enum LanSyncAddress {
    public static func localIPv4() -> String? {
        var address: String?
        var ifaddr: UnsafeMutablePointer<ifaddrs>?
        guard getifaddrs(&ifaddr) == 0, let first = ifaddr else { return nil }
        defer { freeifaddrs(ifaddr) }
        var ptr: UnsafeMutablePointer<ifaddrs>? = first
        while let current = ptr {
            let flags = Int32(current.pointee.ifa_flags)
            if (flags & IFF_UP) != 0 && (flags & IFF_LOOPBACK) == 0,
               let addr = current.pointee.ifa_addr,
               addr.pointee.sa_family == UInt8(AF_INET) {
                var hostname = [CChar](repeating: 0, count: Int(NI_MAXHOST))
                if getnameinfo(addr, socklen_t(addr.pointee.sa_len),
                               &hostname, socklen_t(hostname.count),
                               nil, 0, NI_NUMERICHOST) == 0 {
                    let ip = String(cString: hostname)
                    let name = String(cString: current.pointee.ifa_name)
                    if name.hasPrefix("en") {
                        address = ip
                        break
                    }
                    if address == nil { address = ip }
                }
            }
            ptr = current.pointee.ifa_next
        }
        return address
    }

    public static func makeToken() -> String {
        String((0..<8).map { _ in "ABCDEFGHJKLMNPQRSTUVWXYZ23456789".randomElement()! })
    }

    public static func qrString(host: String, port: UInt16, token: String) -> String {
        "bulusky://sync?host=\(host)&port=\(port)&token=\(token)"
    }

    public static func parse(_ raw: String) -> (host: String, port: UInt16, token: String)? {
        let trimmed = raw.trimmingCharacters(in: .whitespacesAndNewlines)
        guard let comps = URLComponents(string: trimmed),
              comps.scheme == "bulusky" else { return nil }
        let query = Dictionary((comps.queryItems ?? []).map { ($0.name, $0.value ?? "") },
                               uniquingKeysWith: { first, _ in first })
        guard let host = query["host"], !host.isEmpty,
              let portText = query["port"], let port = UInt16(portText),
              let token = query["token"], !token.isEmpty else { return nil }
        return (host, port, token)
    }
}

/// Receiver: listens on the LAN, shows a QR code, accepts one payload whose
/// token matches the QR code, then stops.
@MainActor
public final class LanSyncReceiver: ObservableObject {
    @Published public private(set) var qrString: String = ""
    @Published public private(set) var statusText: String = "尚未开始接收"
    @Published public private(set) var isListening: Bool = false

    private var listener: NWListener?
    private var token: String = ""
    public var onPayload: ((LanSyncPayload) -> Void)?

    public init() {}

    public func start() {
        stop()
        token = LanSyncAddress.makeToken()
        do {
            let listener = try NWListener(using: .tcp)
            self.listener = listener
            listener.stateUpdateHandler = { [weak self] state in
                Task { @MainActor in
                    guard let self else { return }
                    switch state {
                    case .ready:
                        if let port = self.listener?.port?.rawValue,
                           let host = LanSyncAddress.localIPv4() {
                            self.qrString = LanSyncAddress.qrString(host: host, port: port, token: self.token)
                            self.statusText = "请用另一台设备扫码推送（同一局域网）"
                            self.isListening = true
                        } else {
                            self.statusText = "未能获取局域网地址，请检查 Wi-Fi 连接。"
                        }
                    case .failed:
                        self.statusText = "接收启动失败，请检查局域网权限后重试。"
                        self.isListening = false
                    default:
                        break
                    }
                }
            }
            listener.newConnectionHandler = { [weak self] connection in
                Task { @MainActor in
                    self?.handle(connection)
                }
            }
            listener.start(queue: .main)
        } catch {
            statusText = "接收启动失败，请稍后重试。"
        }
    }

    public func stop() {
        listener?.cancel()
        listener = nil
        isListening = false
        qrString = ""
    }

    private func handle(_ connection: NWConnection) {
        connection.start(queue: .main)
        receiveAll(connection, buffer: Data())
    }

    private func receiveAll(_ connection: NWConnection, buffer: Data) {
        connection.receive(minimumIncompleteLength: 1, maximumLength: 65536) { [weak self] data, _, isComplete, error in
            Task { @MainActor in
                guard let self else { return }
                var next = buffer
                if let data { next.append(data) }
                if isComplete || error != nil {
                    self.finish(connection, data: next)
                } else {
                    self.receiveAll(connection, buffer: next)
                }
            }
        }
    }

    private func finish(_ connection: NWConnection, data: Data) {
        defer { connection.cancel() }
        guard let payload = try? JSONDecoder().decode(LanSyncPayload.self, from: data),
              payload.token == token else {
            statusText = "收到无效的同步数据，已忽略。"
            return
        }
        onPayload?(payload)
        statusText = "同步完成，已接收 \(payload.subscriptions.count) 个订阅。"
        stop()
        statusText = "同步完成，已接收订阅与喜欢列表。"
    }
}

/// Sender: connects to the receiver from the scanned QR string and pushes once.
public enum LanSyncSender {
    public static func send(qrString: String,
                            subscriptions: [SubscriptionRefreshState],
                            favoriteKeys: [String]) async -> String {
        guard let target = LanSyncAddress.parse(qrString) else {
            return "二维码无效，请重新扫码。"
        }
        let payload = LanSyncPayload(token: target.token,
                                     subscriptions: subscriptions,
                                     favoriteKeys: favoriteKeys)
        guard let data = try? JSONEncoder().encode(payload),
              let port = NWEndpoint.Port(rawValue: target.port) else {
            return "同步数据准备失败，请重试。"
        }
        return await withCheckedContinuation { continuation in
            let connection = NWConnection(host: NWEndpoint.Host(target.host), port: port, using: .tcp)
            var finished = false
            func done(_ message: String) {
                if finished { return }
                finished = true
                connection.cancel()
                continuation.resume(returning: message)
            }
            connection.stateUpdateHandler = { state in
                switch state {
                case .ready:
                    connection.send(content: data, completion: .contentProcessed { error in
                        if error == nil {
                            // Half-close so the receiver sees end-of-data.
                            connection.send(content: nil, isComplete: true, completion: .contentProcessed { _ in
                                done("已推送到另一台设备。")
                            })
                        } else {
                            done("推送失败，请确认两台设备在同一局域网。")
                        }
                    })
                case .failed, .cancelled:
                    done("连接失败，请确认两台设备在同一局域网。")
                default:
                    break
                }
            }
            connection.start(queue: .main)
            DispatchQueue.main.asyncAfter(deadline: .now() + 12) {
                done("连接超时，请确认两台设备在同一局域网。")
            }
        }
    }
}
