import CoreImage.CIFilterBuiltins
import ServiceManagement
import SwiftUI

private let amber = Color(red: 1, green: 0.72, blue: 0.24)

@main
struct MyClipApp: App {
    @StateObject private var hub = Hub()

    init() {
        // Register once so turning it off in System Settings sticks.
        let defaults = UserDefaults.standard
        guard ProcessInfo.processInfo.environment["MYCLIP_HOME"] == nil, !defaults.bool(forKey: "loginItem") else { return }
        do {
            try SMAppService.mainApp.register()
            defaults.set(true, forKey: "loginItem")
        } catch { NSLog("Login item: \(error)") }
    }

    var body: some Scene {
        MenuBarExtra {
            Panel(hub: hub)
        } label: {
            Image(systemName: hub.enabled ? "doc.on.clipboard.fill" : "doc.on.clipboard")
                .accessibilityLabel(hub.enabled ? "MyClip" : "MyClip, off on this Mac")
        }
        .menuBarExtraStyle(.window)
    }
}

struct Panel: View {
    @ObservedObject var hub: Hub

    var body: some View {
        VStack(alignment: .leading, spacing: 12) {
            HStack(spacing: 10) {
                Image(nsImage: NSApp.applicationIconImage).resizable().frame(width: 34, height: 34)
                VStack(alignment: .leading, spacing: 1) {
                    Text("MyClip").font(.headline)
                    Text(status).font(.caption).foregroundStyle(.secondary)
                }
                Spacer()
                Menu {
                    Button("Quit MyClip") { NSApp.terminate(nil) }
                } label: {
                    Image(systemName: "ellipsis.circle")
                }
                .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().tint(.secondary)
                .accessibilityLabel("More")
            }

            if hub.address == nil {
                Notice(icon: "network.slash", text: "Tailscale is off. Connect it to sync.")
            }
            if !hub.canRead {
                Notice(icon: "lock", text: "Let MyClip paste from other apps so it can see what you copy.", action: "Open") {
                    NSWorkspace.shared.open(
                        URL(string: "x-apple.systempreferences:com.apple.preference.security?Privacy_Pasteboard")!)
                }
            }

            VStack(spacing: 0) {
                ForEach(hub.devices) { device in
                    if device.id != hub.devices.first?.id { Divider().padding(.leading, 44) }
                    Row(hub: hub, device: device)
                }
            }
            .background(.quaternary.opacity(0.5), in: .rect(cornerRadius: 12))

            if let link = hub.pairing {
                Pairing(link: link, number: hub.number ?? "") { hub.stopPairing() }
            } else {
                Button { hub.startPairing() } label: {
                    Label("Pair a Phone", systemImage: "smartphone").frame(maxWidth: .infinity)
                }
                .controlSize(.large).disabled(hub.address == nil)
            }
        }
        .padding(14)
        .frame(width: 320)
        .tint(amber)
    }

    private var status: String {
        guard let last = hub.last else {
            return hub.devices.count == 1 ? "No phones paired yet" : "Copy something to sync it"
        }
        return "\(last.text) at \(last.time.formatted(date: .omitted, time: .shortened))"
    }
}

private struct Row: View {
    let hub: Hub
    let device: Device
    @State private var removing = false

    var body: some View {
        HStack(spacing: 10) {
            Image(systemName: device.kind == "mac" ? "laptopcomputer" : "smartphone")
                .font(.system(size: 17)).frame(width: 24).foregroundStyle(device.enabled ? amber : .secondary)
            VStack(alignment: .leading, spacing: 1) {
                Text(device.name).lineLimit(1)
                Text(detail).font(.caption).foregroundStyle(.secondary)
            }
            Spacer()
            if device.kind != "mac" {
                Menu {
                    Button("Remove…", role: .destructive) { removing = true }
                } label: {
                    Image(systemName: "ellipsis")
                }
                .menuStyle(.borderlessButton).menuIndicator(.hidden).fixedSize().tint(.secondary)
                .accessibilityLabel("Options for \(device.name)")
            }
            Toggle(device.name, isOn: Binding(get: { device.enabled }, set: { hub.setEnabled(device.id, $0) }))
                .toggleStyle(AmberSwitch())
        }
        .padding(.horizontal, 10).padding(.vertical, 9)
        if removing {
            HStack {
                Text("Remove this phone?").font(.caption)
                Spacer()
                Button("Cancel") { removing = false }
                Button("Remove", role: .destructive) { hub.remove(device.id) }
            }
            .controlSize(.small).padding(.horizontal, 10).padding(.bottom, 9)
        }
    }

    private var detail: String {
        if !device.enabled { return "Not syncing" }
        if device.kind == "mac" { return "This Mac" }
        return device.online ? "Connected" : "Offline"
    }
}

/// The system switch turns gray while another app is active, so on and off look alike.
private struct AmberSwitch: ToggleStyle {
    func makeBody(configuration: Configuration) -> some View {
        Button { withAnimation(.snappy(duration: 0.18)) { configuration.isOn.toggle() } } label: {
            Capsule().fill(configuration.isOn ? amber : Color.secondary.opacity(0.35)).frame(width: 38, height: 22)
                .overlay(alignment: configuration.isOn ? .trailing : .leading) {
                    Circle().fill(.white).shadow(radius: 1, y: 0.5).padding(2)
                }
        }
        .buttonStyle(.plain)
        .accessibilityRepresentation { Toggle(isOn: configuration.$isOn) { configuration.label } }
    }
}

private struct Notice: View {
    let icon, text: String
    var action: String?
    var run: () -> Void = {}

    var body: some View {
        HStack(alignment: .firstTextBaseline, spacing: 8) {
            Image(systemName: icon)
            Text(text).fixedSize(horizontal: false, vertical: true)
            Spacer(minLength: 0)
            if let action { Button(action, action: run).controlSize(.small) }
        }
        .font(.callout).padding(10)
        .frame(maxWidth: .infinity, alignment: .leading)
        .background(amber.opacity(0.18), in: .rect(cornerRadius: 10))
    }
}

private struct Pairing: View {
    let link, number: String
    let cancel: () -> Void

    var body: some View {
        VStack(spacing: 10) {
            Text("Open MyClip on your phone and tap Pair. Make sure it shows this number:")
                .font(.callout).foregroundStyle(.secondary).multilineTextAlignment(.center)
                .fixedSize(horizontal: false, vertical: true)
            Text(number).font(.system(size: 34, weight: .bold, design: .rounded)).monospacedDigit().kerning(5)
                .accessibilityLabel(number.map(String.init).joined(separator: " "))
            Divider()
            Text("Or tap Scan code instead.").font(.callout).foregroundStyle(.secondary)
            if let code {
                Image(nsImage: code).interpolation(.none).resizable().frame(width: 150, height: 150)
                    .padding(10).background(.white, in: .rect(cornerRadius: 12))
                    .accessibilityLabel("Pairing QR code")
            }
            HStack {
                Button("Copy Link") {
                    // Marked as concealed so it isn't synced or kept by clipboard managers.
                    NSPasteboard.general.clearContents()
                    NSPasteboard.general.setString(link, forType: .string)
                    NSPasteboard.general.setString("", forType: .init("org.nspasteboard.ConcealedType"))
                }
                Button("Cancel", action: cancel)
            }
        }
        .frame(maxWidth: .infinity)
    }

    private var code: NSImage? {
        let filter = CIFilter.qrCodeGenerator()
        filter.message = Data(link.utf8)
        guard let output = filter.outputImage?.transformed(by: .init(scaleX: 12, y: 12)) else { return nil }
        let image = NSImage(size: output.extent.size)
        image.addRepresentation(NSCIImageRep(ciImage: output))
        return image
    }
}
