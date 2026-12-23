package nl.fiechtor.agent;

import java.io.File;

// Pure-Java check that a session file path stays inside a profile's sessions directory.
final class SessionPaths {
    private SessionPaths() {}

    static boolean isInside(File sessionsDir, String candidatePath) {
        if (sessionsDir == null || candidatePath == null || candidatePath.isEmpty()) return false;
        try {
            File dir = sessionsDir.getCanonicalFile();
            File file = new File(candidatePath).getCanonicalFile();
            String dirPath = dir.getPath();
            String prefix = dirPath.endsWith(File.separator) ? dirPath : dirPath + File.separator;
            return file.getPath().startsWith(prefix);
        } catch (Exception e) {
            return false;
        }
    }
}
