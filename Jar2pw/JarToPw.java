import java.awt.*;
import java.awt.datatransfer.DataFlavor;
import java.io.*;
import java.net.URI;
import java.net.URLEncoder;
import java.net.http.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.security.MessageDigest;
import java.util.List;
import java.util.Map;
import java.util.concurrent.ConcurrentHashMap;
import java.util.regex.*;
import javax.swing.*;

public class JarToPw {
    private static final HttpClient HTTP = HttpClient.newHttpClient();
    private static final String USER_AGENT = "AtomicOrbit-JarToPw/1.0";
    private static final String REPO_PATH = "/Create-Atomic-Orbit/Atomic-Orbit/main/mods/";
    private static final Map<String, String> READY_TOMLS = new ConcurrentHashMap<>();

    public static void main(String[] args) {
        SwingUtilities.invokeLater(() -> {
            JFrame frame = new JFrame("JAR to Packwiz (.pw.toml)");
            frame.setDefaultCloseOperation(JFrame.EXIT_ON_CLOSE);
            frame.setSize(660, 440);
            frame.setLocationRelativeTo(null);

            JLabel drop = new JLabel("Drag and drop mod .jar files here", SwingConstants.CENTER);
            drop.setPreferredSize(new Dimension(640, 90));
            drop.setBorder(BorderFactory.createDashedBorder(new Color(91, 124, 250), 2, 6, 4, true));

            JPanel listPanel = new JPanel();
            listPanel.setLayout(new BoxLayout(listPanel, BoxLayout.Y_AXIS));

            JButton saveAllBtn = new JButton("Save All to Folder (0)");
            saveAllBtn.setEnabled(false);
            saveAllBtn.addActionListener(e -> {
                if (READY_TOMLS.isEmpty()) return;
                JFileChooser chooser = new JFileChooser();
                chooser.setDialogTitle("Choose folder for all .pw.toml files");
                chooser.setFileSelectionMode(JFileChooser.DIRECTORIES_ONLY);
                if (chooser.showSaveDialog(frame) == JFileChooser.APPROVE_OPTION) {
                    Path dir = chooser.getSelectedFile().toPath();
                    int saved = 0;
                    try {
                        for (Map.Entry<String, String> entry : READY_TOMLS.entrySet()) {
                            Files.writeString(dir.resolve(entry.getKey()), entry.getValue());
                            saved++;
                        }
                        JOptionPane.showMessageDialog(frame, "Saved " + saved + " file(s) to:\n" + dir);
                    } catch (IOException ex) {
                        JOptionPane.showMessageDialog(frame, "Save failed: " + ex.getMessage());
                    }
                }
            });

            drop.setTransferHandler(new TransferHandler() {
                @Override
                public boolean canImport(TransferSupport support) {
                    return support.isDataFlavorSupported(DataFlavor.javaFileListFlavor);
                }

                @Override
                @SuppressWarnings("unchecked")
                public boolean importData(TransferSupport support) {
                    try {
                        List<File> files = (List<File>) support.getTransferable()
                            .getTransferData(DataFlavor.javaFileListFlavor);
                        for (File f : files) {
                            if (f.getName().toLowerCase().endsWith(".jar")) {
                                processJar(frame, listPanel, saveAllBtn, f.toPath());
                            }
                        }
                        return true;
                    } catch (Exception ex) {
                        return false;
                    }
                }
            });

            frame.add(drop, BorderLayout.NORTH);
            frame.add(new JScrollPane(listPanel), BorderLayout.CENTER);
            frame.add(saveAllBtn, BorderLayout.SOUTH);
            frame.setVisible(true);
        });
    }

    private static void processJar(JFrame frame, JPanel listPanel, JButton saveAllBtn, Path jarPath) {
        String localName = jarPath.getFileName().toString();
        JPanel row = new JPanel(new BorderLayout(8, 0));
        row.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        row.setBorder(BorderFactory.createEmptyBorder(4, 10, 4, 10));
        JLabel status = new JLabel("Checking " + localName + "...");
        row.add(status, BorderLayout.CENTER);
        listPanel.add(row, 0);
        listPanel.revalidate();
        listPanel.repaint();
        new Thread(() -> {
            try {
                String sha1 = sha1Hex(jarPath);
                String apiHost = "api" + "." + "modrinth" + ".com";
                String apiBase = "https:" + "//" + apiHost + "/v2/";

                HttpResponse<String> verRes = HTTP.send(
                    HttpRequest.newBuilder(URI.create(apiBase + "version_file/" + sha1 + "?algorithm=sha1"))
                        .header("User-Agent", USER_AGENT)
                        .GET()
                        .build(),
                    HttpResponse.BodyHandlers.ofString()
                );

                String title;
                String slug;
                String pwFileName;
                String toml;
                String labelText;

                if (verRes.statusCode() == 200) {
                    String verJson = verRes.body();
                    String versionId = extractString(verJson, "id");
                    String projectId = extractString(verJson, "project_id");
                    String dlUrl = extractString(verJson, "url");
                    String remoteName = extractString(verJson, "filename");
                    if (remoteName == null || remoteName.isEmpty()) remoteName = localName;

                    if (versionId == null || projectId == null || dlUrl == null) {
                        throw new IOException("Missing fields in Modrinth response");
                    }

                    HttpResponse<String> projRes = HTTP.send(
                        HttpRequest.newBuilder(URI.create(apiBase + "project/" + projectId))
                            .header("User-Agent", USER_AGENT)
                            .GET()
                            .build(),
                        HttpResponse.BodyHandlers.ofString()
                    );

                    String fallbackTitle = remoteName.replaceAll("(?i)\\.jar$", "");
                    title = projRes.statusCode() == 200 ? extractString(projRes.body(), "title") : null;
                    slug = projRes.statusCode() == 200 ? extractString(projRes.body(), "slug") : null;
                    if (title == null || title.isEmpty()) title = fallbackTitle;
                    if (slug == null || slug.isEmpty()) slug = slugify(title);

                    toml = String.join("\n",
                        "name = " + quoteToml(title),
                        "filename = " + quoteToml(remoteName),
                        "side = \"both\"",
                        "",
                        "[download]",
                        "url = " + quoteToml(dlUrl),
                        "hash-format = \"sha1\"",
                        "hash = " + quoteToml(sha1),
                        "",
                        "[update]",
                        "[update.modrinth]",
                        "mod-id = " + quoteToml(projectId),
                        "version = " + quoteToml(versionId),
                        ""
                    );
                    pwFileName = slug + ".pw.toml";
                    labelText = "[Modrinth] " + title + " -> " + pwFileName;
                } else if (verRes.statusCode() == 404) {
                    String rawHost = "raw" + "." + "github" + "usercontent" + ".com";
                    String encodedFile = URLEncoder.encode(localName, StandardCharsets.UTF_8).replace("+", "%20");
                    String dlUrl = "https:" + "//" + rawHost + REPO_PATH + encodedFile;

                    title = localName.replaceAll("(?i)\\.jar$", "");
                    slug = slugify(title);

                    toml = String.join("\n",
                        "name = " + quoteToml(title),
                        "filename = " + quoteToml(localName),
                        "side = \"both\"",
                        "",
                        "[download]",
                        "url = " + quoteToml(dlUrl),
                        "hash-format = \"sha1\"",
                        "hash = " + quoteToml(sha1),
                        ""
                    );
                    pwFileName = slug + ".pw.toml";
                    labelText = "[Direct JAR] " + localName + " -> " + pwFileName + " (upload both to mods/)";
                } else {
                    int code = verRes.statusCode();
                    SwingUtilities.invokeLater(() -> {
                        status.setText(localName + " - Modrinth returned HTTP " + code);
                        listPanel.revalidate();
                        listPanel.repaint();
                    });
                    return;
                }

                READY_TOMLS.put(pwFileName, toml);

                SwingUtilities.invokeLater(() -> {
                    status.setText(labelText);
                    saveAllBtn.setText("Save All to Folder (" + READY_TOMLS.size() + ")");
                    saveAllBtn.setEnabled(true);
                    JButton saveBtn = new JButton("Save .pw.toml");
                    saveBtn.addActionListener(e -> {
                        JFileChooser chooser = new JFileChooser();
                        chooser.setSelectedFile(new File(pwFileName));
                        if (chooser.showSaveDialog(frame) == JFileChooser.APPROVE_OPTION) {
                            try {
                                Files.writeString(chooser.getSelectedFile().toPath(), toml);
                            } catch (IOException ex) {
                                JOptionPane.showMessageDialog(frame, "Save failed: " + ex.getMessage());
                            }
                        }
                    });
                    row.add(saveBtn, BorderLayout.EAST);
                    row.revalidate();
                    listPanel.revalidate();
                    listPanel.repaint();
                });
            } catch (Exception ex) {
                String msg = ex.getClass().getSimpleName()
                    + (ex.getMessage() != null ? ": " + ex.getMessage() : "");
                SwingUtilities.invokeLater(() -> {
                    status.setText(localName + " - " + msg);
                    listPanel.revalidate();
                    listPanel.repaint();
                });
            }
        }).start();
    }

    private static String sha1Hex(Path file) throws Exception {
        MessageDigest md = MessageDigest.getInstance("SHA-1");
        try (InputStream in = Files.newInputStream(file)) {
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) != -1) md.update(buf, 0, n);
        }
        StringBuilder sb = new StringBuilder();
        for (byte b : md.digest()) sb.append(String.format("%02x", b));
        return sb.toString();
    }

    private static String extractString(String json, String key) {
        if (json == null) return null;
        Matcher m = Pattern.compile("\"" + Pattern.quote(key) + "\"\\s*:\\s*\"((?:\\\\.|[^\"\\\\])*)\"").matcher(json);
        return m.find() ? m.group(1).replace("\\\"", "\"").replace("\\\\", "\\") : null;
    }

    private static String quoteToml(String s) {
        if (s == null) return "\"\"";
        return "\"" + s.replace("\\", "\\\\").replace("\"", "\\\"") + "\"";
    }

    private static String slugify(String s) {
        String out = s.toLowerCase().replaceAll("[^a-z0-9]+", "-").replaceAll("^-|-$", "");
        return out.isEmpty() ? "mod" : out;
    }
}
