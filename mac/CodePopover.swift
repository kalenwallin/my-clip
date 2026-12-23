import SwiftUI

/// Shows that a one-time code was copied, under the menu bar icon.
///
/// It is a panel that never takes focus, so you can keep typing where the code goes. SwiftUI's menu
/// bar item doesn't offer its button, which a real popover needs.
@MainActor
final class CodePopover {
    private var panel: NSPanel?
    private var closing: Task<Void, Never>?

    func show(_ code: String, from name: String) {
        panel?.close()
        let content = Content(rootView: CodeView(code: code, name: name, revealed: false))
        content.onHover = { [weak self, weak content] inside in
            content?.rootView.revealed = inside
            // Stays open while the code is being read.
            if inside { self?.closing?.cancel() } else { self?.close(after: 2) }
        }
        content.onClick = { [weak self] in self?.close(after: 0) }
        let size = content.fittingSize
        let panel = NSPanel(
            contentRect: NSRect(origin: origin(size), size: size), styleMask: [.borderless, .nonactivatingPanel],
            backing: .buffered, defer: false)
        panel.contentView = content
        panel.isOpaque = false
        panel.backgroundColor = .clear
        panel.level = .popUpMenu
        // Also over fullscreen apps.
        panel.collectionBehavior = [.canJoinAllSpaces, .fullScreenAuxiliary, .stationary]
        panel.isReleasedWhenClosed = false
        panel.becomesKeyOnlyIfNeeded = true
        panel.alphaValue = 0
        panel.orderFrontRegardless()
        panel.animator().alphaValue = 1
        self.panel = panel
        NSSound(named: "Tink")?.play()
        NSAccessibility.post(
            element: NSApp as Any, notification: .announcementRequested,
            userInfo: [.announcement: "One-time code copied", .priority: NSAccessibilityPriorityLevel.high.rawValue])
        close(after: 5)
    }

    private func close(after seconds: Double) {
        closing?.cancel()
        closing = Task { [weak self] in
            try? await Task.sleep(for: .seconds(seconds))
            guard !Task.isCancelled, let panel = self?.panel else { return }
            await NSAnimationContext.runAnimationGroup { _ in panel.animator().alphaValue = 0 }
            // A newer code may have replaced it during the fade.
            panel.close()
            if self?.panel === panel { self?.panel = nil }
        }
    }

    /// Centers it under the icon, or uses the corner of the screen if the icon is hidden.
    private func origin(_ size: NSSize) -> NSPoint {
        let icon = NSApp.windows.first { $0.className.contains("StatusBarWindow") && $0.frame.width > 0 }
        guard let icon, let screen = icon.screen else {
            let area = (NSScreen.main ?? NSScreen.screens[0]).visibleFrame
            return NSPoint(x: area.maxX - size.width - 8, y: area.maxY - size.height - 4)
        }
        let area = screen.visibleFrame
        let x = min(max(icon.frame.midX - size.width / 2, area.minX + 8), area.maxX - size.width - 8)
        return NSPoint(x: x, y: icon.frame.minY - size.height - 4)
    }
}

/// SwiftUI only reports hovering while the app is active, and MyClip isn't.
private final class Content: NSHostingView<CodeView> {
    var onHover: (Bool) -> Void = { _ in }
    var onClick: () -> Void = {}

    override func updateTrackingAreas() {
        super.updateTrackingAreas()
        trackingAreas.filter { $0.owner === self && $0.userInfo?["code"] != nil }.forEach(removeTrackingArea)
        addTrackingArea(NSTrackingArea(
            rect: bounds, options: [.mouseEnteredAndExited, .activeAlways], owner: self, userInfo: ["code": true]))
    }
    override func mouseEntered(with event: NSEvent) { onHover(true) }
    override func mouseExited(with event: NSEvent) { onHover(false) }
    override func mouseDown(with event: NSEvent) { onClick() }
    override func acceptsFirstMouse(for event: NSEvent?) -> Bool { true }
}

private struct CodeView: View {
    let code, name: String
    var revealed: Bool

    var body: some View {
        VStack(spacing: 10) {
            HStack(spacing: 8) {
                Image(systemName: "checkmark.circle.fill").font(.system(size: 22)).foregroundStyle(.black, amber)
                VStack(alignment: .leading, spacing: 0) {
                    Text("Code copied").font(.headline)
                    Text("From \(name)").font(.caption).foregroundStyle(.secondary).lineLimit(1)
                }
                Spacer(minLength: 0)
            }
            // Hidden at first, in case someone else can see the screen.
            Text(revealed ? code : String(repeating: "•", count: code.count))
                .font(.system(size: 22, weight: .bold, design: .rounded)).monospacedDigit().kerning(3)
                .lineLimit(1).minimumScaleFactor(0.6)
                .frame(maxWidth: .infinity, minHeight: 38)
                .background(.quaternary.opacity(0.6), in: .rect(cornerRadius: 10))
        }
        .padding(12)
        .frame(width: 230)
        .background(.regularMaterial, in: .rect(cornerRadius: 16))
        .overlay { RoundedRectangle(cornerRadius: 16).strokeBorder(.primary.opacity(0.12)) }
    }
}
