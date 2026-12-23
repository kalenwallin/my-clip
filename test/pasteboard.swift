// Reads or writes a named pasteboard, so tests never touch the real clipboard.
// pasteboard NAME get | set TEXT | secret TEXT | png FILE | clop FILE | type
import AppKit

let args = CommandLine.arguments
let board = NSPasteboard(name: .init(args[1]))
switch args[2] {
case "get": print(board.string(forType: .string) ?? "", terminator: "")
case "type": print((board.types ?? []).map(\.rawValue).joined(separator: " "), terminator: "")
case "tiff": print(board.data(forType: .tiff)?.count ?? 0, terminator: "")
case "png", "clop":
    board.clearContents()
    board.setData(try! Data(contentsOf: URL(filePath: args[3])), forType: .png)
    if args[2] == "clop" { board.setString("true", forType: .init("clop.optimisation.status")) }
default:
    board.clearContents()
    board.setString(args[3], forType: .string)
    if args[2] == "secret" { board.setString("", forType: .init("org.nspasteboard.ConcealedType")) }
}
