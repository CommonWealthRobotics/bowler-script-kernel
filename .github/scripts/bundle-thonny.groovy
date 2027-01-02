import com.neuronrobotics.bowlerstudio.scripting.DownloadManager

import java.nio.file.Files
import java.util.zip.ZipFile

if (args.length > 1) {
    throw new IllegalArgumentException('Usage: bundle-thonny.groovy [BowlerStudioInstall.zip]')
}

// Resolve through the application descriptor; archive verification must not download.
def executable = DownloadManager.getRunExecutable('thonny', null, args.length == 1)
def bundle = new File(System.getProperty('user.home'), 'bin/BowlerStudioInstall').canonicalFile.toPath()
if (executable == null || !executable.isFile() || executable.length() == 0) {
    throw new IllegalStateException("Required Thonny executable is missing or empty: ${executable}")
}
def path = executable.canonicalFile.toPath()
if (!path.startsWith(bundle.resolve('thonny'))) {
    throw new IllegalStateException("Thonny must be bundled, not supplied by a system installation: ${path}")
}
if (!Files.isExecutable(path)) {
    throw new IllegalStateException("Thonny is not executable: ${path}")
}
def entryName = bundle.relativize(path).toString().replace('\\', '/')
if (args.length == 1) {
    new ZipFile(args[0]).withCloseable { archive ->
        def entry = archive.getEntry(entryName)
        if (entry == null || entry.isDirectory() || entry.size != executable.length()) {
            throw new IllegalStateException("Required Thonny executable is missing or incomplete in ${args[0]}: ${entryName}")
        }
    }
    println "Verified bundled Thonny in ${args[0]}: ${entryName}"
} else {
    println "Downloaded and verified bundled Thonny: ${path}"
}
