// Seals a directory exactly as Tinycast's BackupArchive.seal does, with Apple's own encoder.
import AppleArchive
import Foundation
import System

let arguments = CommandLine.arguments
let keySet = ArchiveHeader.FieldKeySet("TYP,PAT,DAT,MOD,MTM")!
let destination = ArchiveByteStream.fileStream(
    path: FilePath(arguments[2]), mode: .writeOnly, options: [.create, .truncate],
    permissions: FilePermissions(rawValue: 0o600))!
let compressor = ArchiveByteStream.compressionStream(using: .lzfse, writingTo: destination)!
try ArchiveStream.withEncodeStream(writingTo: compressor) { encoder in
    try encoder.writeDirectoryContents(archiveFrom: FilePath(arguments[1]), keySet: keySet)
}
try compressor.close()
try destination.close()
