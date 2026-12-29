package satcol.desktop;

import java.nio.file.AccessDeniedException;
import java.nio.file.FileSystemException;
import java.nio.file.Path;

/** Says why a file can't be used. Java's own message is often only the path. */
final class FileProblem {
    private FileProblem() {}

    static String reading(Exception ex) {
        if (ex instanceof AccessDeniedException e && e.getFile() != null)
            return "you are not allowed to read " + e.getFile() + ".";
        return other(ex);
    }

    static String writing(Exception ex) {
        if (ex instanceof AccessDeniedException e && e.getFile() != null) {
            // The file is a temporary one, so its name would not help.
            Path folder = Path.of(e.getFile()).getParent();
            return "you are not allowed to change files in " + (folder == null ? e.getFile() : folder) + ".";
        }
        return other(ex);
    }

    private static String other(Exception ex) {
        if (ex instanceof FileSystemException e && e.getFile() != null)
            return (e.getReason() == null ? "this file or folder can't be used" : e.getReason())
                    + ": "
                    + e.getFile();
        return ex.getMessage() == null ? "the cause is unknown." : ex.getMessage();
    }
}
