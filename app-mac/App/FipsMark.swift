import AppKit

/// The one-colour FIPS mesh mark (five nodes and their links), the same
/// drawing as the Android app's status icon (`res/drawable/ic_stat_node.xml`,
/// a 24-unit viewport). As a template image macOS tints it to match the menu
/// bar, so it is never multicoloured.
enum FipsMark {
    private static let nodes: [(CGFloat, CGFloat, CGFloat)] = [
        (12, 4, 2), (5, 9, 2), (19, 9, 2), (8, 19, 2), (16, 19, 2), (12, 13, 1.6),
    ]
    private static let links: [(Int, Int)] = [
        (0, 1), (0, 2), (1, 2), (1, 3), (2, 4), (3, 4), (0, 5), (1, 5), (2, 5), (3, 5), (4, 5),
    ]

    /// A template image `points` tall, for the menu bar (18 pt there).
    static func image(points: CGFloat = 18) -> NSImage {
        let img = NSImage(size: NSSize(width: points, height: points), flipped: true) { rect in
            let s = rect.width / 24
            NSColor.black.set()
            let lines = NSBezierPath()
            lines.lineWidth = 1.2 * s
            lines.lineCapStyle = .round
            for (a, b) in links {
                lines.move(to: NSPoint(x: nodes[a].0 * s, y: nodes[a].1 * s))
                lines.line(to: NSPoint(x: nodes[b].0 * s, y: nodes[b].1 * s))
            }
            lines.stroke()
            for (x, y, r) in nodes {
                NSBezierPath(ovalIn: NSRect(x: (x - r) * s, y: (y - r) * s, width: 2 * r * s, height: 2 * r * s)).fill()
            }
            return true
        }
        img.isTemplate = true
        img.accessibilityDescription = "FIPS Node"
        return img
    }
}
