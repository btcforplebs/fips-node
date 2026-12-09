import XCTest
import AppKit

final class MenuBarTests: XCTestCase {
    func testPeerCountReadsShowPeers() {
        XCTAssertEqual(MenuBarText.peerCount(Data(#"{"peers":[]}"#.utf8)), 0)
        XCTAssertEqual(MenuBarText.peerCount(Data(#"{"peers":[{"npub":"a"},{"npub":"b"}]}"#.utf8)), 2)
        XCTAssertNil(MenuBarText.peerCount(Data(#"{"sessions":[]}"#.utf8)), "another reply is not 0 peers")
        XCTAssertNil(MenuBarText.peerCount(Data("not json".utf8)))
    }

    func testPeerWords() {
        XCTAssertEqual(MenuBarText.peers(nil), "Peers: checking…")
        XCTAssertEqual(MenuBarText.peers(0), "No peers yet")
        XCTAssertEqual(MenuBarText.peers(1), "1 peer")
        XCTAssertEqual(MenuBarText.peers(3), "3 peers")
    }

    /// The menu bar icon is a one-colour template, 18 pt, in the logo's shape:
    /// ink on the raised tip and in the body, none beside the tip or in a corner.
    func testMarkIsAMonochromeTemplate() throws {
        let img = FipsMark.image()
        XCTAssertTrue(img.isTemplate)
        XCTAssertEqual(img.size, NSSize(width: 18, height: 18))
        let rep = try XCTUnwrap(NSBitmapImageRep(bitmapDataPlanes: nil, pixelsWide: 24, pixelsHigh: 24, bitsPerSample: 8,
                                                 samplesPerPixel: 4, hasAlpha: true, isPlanar: false,
                                                 colorSpaceName: .deviceRGB, bytesPerRow: 0, bitsPerPixel: 0))
        NSGraphicsContext.saveGraphicsState()
        NSGraphicsContext.current = NSGraphicsContext(bitmapImageRep: rep)
        img.draw(in: NSRect(x: 0, y: 0, width: 24, height: 24))
        NSGraphicsContext.restoreGraphicsState()
        // Bitmap rows run top-down, one pixel per unit of the 24-unit outline.
        XCTAssertGreaterThan(rep.colorAt(x: 12, y: 3)?.alphaComponent ?? 0, 0.5, "the raised tip is drawn")
        XCTAssertGreaterThan(rep.colorAt(x: 12, y: 13)?.alphaComponent ?? 0, 0.5, "the body is drawn")
        XCTAssertEqual(rep.colorAt(x: 8, y: 3)?.alphaComponent ?? 1, 0, accuracy: 0.01, "nothing beside the tip")
        XCTAssertEqual(rep.colorAt(x: 1, y: 22)?.alphaComponent ?? 1, 0, accuracy: 0.01, "corner is empty")
        var colours = Set<String>()
        for x in 0..<24 { for y in 0..<24 {
            if let c = rep.colorAt(x: x, y: y), c.alphaComponent > 0.9 {
                colours.insert(String(format: "%.2f,%.2f,%.2f", c.redComponent, c.greenComponent, c.blueComponent))
            }
        } }
        XCTAssertEqual(colours, ["0.00,0.00,0.00"], "one colour only")
    }
}
