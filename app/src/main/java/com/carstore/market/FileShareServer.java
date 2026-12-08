package com.carstore.market;

import android.content.Context;

import java.io.BufferedInputStream;
import java.io.BufferedOutputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.io.UnsupportedEncodingException;
import java.net.Inet4Address;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.NetworkInterface;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.URLDecoder;
import java.net.URLEncoder;
import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Date;
import java.util.Enumeration;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/**
 * 局域网文件共享：把车机下载目录用 HTTP 暴露出来，手机（安卓 / 鸿蒙）与电脑
 * 用浏览器即可浏览、下载、上传、重命名、删除。
 *
 * 服务绑定 0.0.0.0，因此三种组网都能访问：
 * 1) 车机自己开热点，其它设备连车机；2) 车机连手机热点；
 * 3) 车机与手机 / 电脑连同一个路由器或第三方热点。
 */
public class FileShareServer {

    /** 固定端口，方便手机 / 电脑记住地址 */
    public static final int PORT = 8899;

    private final Context context;
    private final File root;
    private final ExecutorService pool = Executors.newFixedThreadPool(6);
    private ServerSocket serverSocket;
    private Thread acceptThread;
    private volatile boolean running;
    private byte[] indexCache;

    public FileShareServer(Context context, File root) {
        this.context = context.getApplicationContext();
        this.root = root;
    }

    public boolean isRunning() {
        return running;
    }

    public File root() {
        return root;
    }

    public void start() throws IOException {
        if (running) {
            return;
        }
        if (!root.exists()) {
            //noinspection ResultOfMethodCallIgnored
            root.mkdirs();
        }
        ServerSocket ss = new ServerSocket();
        ss.setReuseAddress(true);
        ss.bind(new InetSocketAddress("0.0.0.0", PORT));
        serverSocket = ss;
        running = true;
        acceptThread = new Thread(new Runnable() {
            @Override
            public void run() {
                acceptLoop();
            }
        }, "carstore-share");
        acceptThread.setDaemon(true);
        acceptThread.start();
    }

    public void stop() {
        running = false;
        ServerSocket ss = serverSocket;
        serverSocket = null;
        if (ss != null) {
            try {
                ss.close();
            } catch (IOException ignored) {
            }
        }
        pool.shutdownNow();
    }

    /** 本机所有可用的 IPv4 地址，覆盖热点网卡 / WiFi / 以太网 */
    public static List<String> localAddresses() {
        List<String> out = new ArrayList<>();
        try {
            Enumeration<NetworkInterface> nis = NetworkInterface.getNetworkInterfaces();
            while (nis != null && nis.hasMoreElements()) {
                NetworkInterface ni = nis.nextElement();
                if (ni == null || !ni.isUp() || ni.isLoopback()) {
                    continue;
                }
                Enumeration<InetAddress> addrs = ni.getInetAddresses();
                while (addrs.hasMoreElements()) {
                    InetAddress a = addrs.nextElement();
                    if (a instanceof Inet4Address) {
                        String ip = a.getHostAddress();
                        if (ip != null && !ip.startsWith("127.") && !out.contains(ip)) {
                            out.add(ip);
                        }
                    }
                }
            }
        } catch (Exception ignored) {
        }
        Collections.sort(out);
        return out;
    }

    // ------------------------------------------------------------ 请求循环

    private void acceptLoop() {
        while (running) {
            Socket socket;
            try {
                socket = serverSocket.accept();
            } catch (IOException e) {
                if (!running) {
                    break;
                }
                continue;
            }
            try {
                socket.setSoTimeout(30000);
                pool.execute(new Handler(socket));
            } catch (Exception e) {
                closeQuietly(socket);
            }
        }
    }

    private final class Handler implements Runnable {
        private final Socket socket;

        Handler(Socket socket) {
            this.socket = socket;
        }

        @Override
        public void run() {
            InputStream in = null;
            OutputStream out = null;
            try {
                in = new BufferedInputStream(socket.getInputStream(), 16384);
                out = new BufferedOutputStream(socket.getOutputStream(), 32768);
                String requestLine = readLine(in);
                if (requestLine == null || requestLine.isEmpty()) {
                    return;
                }
                String[] first = requestLine.split(" ");
                if (first.length < 2) {
                    return;
                }
                String method = first[0].toUpperCase(Locale.US);
                String target = first[1];
                Map<String, String> heads = readHeaders(in);

                String path = target;
                String query = "";
                int q = target.indexOf('?');
                if (q >= 0) {
                    path = target.substring(0, q);
                    query = target.substring(q + 1);
                }
                Map<String, String> params = parseQuery(query);

                if ("OPTIONS".equals(method)) {
                    writeText(out, 200, "text/plain; charset=utf-8", "");
                } else if ("/".equals(path) || "/index.html".equals(path)) {
                    serveIndex(out);
                } else if ("/api/list".equals(path)) {
                    serveList(out, params);
                } else if ("/api/download".equals(path)) {
                    serveDownload(out, params, heads.get("range"));
                } else if ("/api/upload".equals(path)) {
                    serveUpload(in, out, heads, params);
                } else if ("/api/mkdir".equals(path)) {
                    serveMkdir(out, params);
                } else if ("/api/rename".equals(path)) {
                    serveRename(out, params);
                } else if ("/api/delete".equals(path)) {
                    serveDelete(out, params);
                } else if ("/api/info".equals(path)) {
                    writeJson(out, "{\"ok\":true,\"root\":\"" + esc(root.getAbsolutePath()) + "\"}");
                } else {
                    writeText(out, 404, "text/plain; charset=utf-8", "404 not found");
                }
                try {
                    out.flush();
                } catch (IOException ignored) {
                }
            } catch (Exception e) {
                try {
                    if (out != null) {
                        writeJson(out, "{\"error\":\"" + esc(String.valueOf(e.getMessage())) + "\"}");
                        out.flush();
                    }
                } catch (Exception ignored) {
                }
            } finally {
                closeQuietly(in);
                closeQuietly(out);
                closeQuietly(socket);
            }
        }
    }

    // ------------------------------------------------------------ 接口实现

    private void serveIndex(OutputStream out) throws IOException {
        if (indexCache == null) {
            InputStream is = null;
            try {
                is = context.getAssets().open("share/index.html");
                indexCache = readAll(is);
            } catch (IOException e) {
                indexCache = ("<html><head><meta charset=\"utf-8\"><meta name=\"viewport\" "
                        + "content=\"width=device-width,initial-scale=1\"></head><body "
                        + "style=\"font-family:sans-serif;padding:24px\"><h3>车机文件互传</h3>"
                        + "<p>内置页面缺失，接口仍可访问：/api/list、/api/download、/api/upload。</p>"
                        + "</body></html>").getBytes("UTF-8");
            } finally {
                closeQuietly(is);
            }
        }
        writeBytes(out, 200, "text/html; charset=utf-8", indexCache);
    }

    private void serveList(OutputStream out, Map<String, String> params) throws IOException {
        File dir = resolve(params.get("p"));
        if (!dir.isDirectory()) {
            writeJson(out, "{\"error\":\"目录不存在\"}");
            return;
        }
        String rel = relative(dir);
        StringBuilder sb = new StringBuilder();
        sb.append("{\"ok\":true,\"path\":\"").append(esc(rel)).append("\",\"parent\":\"")
                .append(esc(parentOf(rel))).append("\",\"items\":[");
        File[] files = dir.listFiles();
        List<File> list = new ArrayList<>();
        if (files != null) {
            Collections.addAll(list, files);
        }
        Collections.sort(list, (a, b) -> {
            if (a.isDirectory() != b.isDirectory()) {
                return a.isDirectory() ? -1 : 1;
            }
            return a.getName().compareToIgnoreCase(b.getName());
        });
        boolean firstItem = true;
        for (File f : list) {
            if (f == null || f.getName().startsWith(".uploading")) {
                continue;
            }
            if (!firstItem) {
                sb.append(',');
            }
            firstItem = false;
            sb.append("{\"name\":\"").append(esc(f.getName())).append("\",\"dir\":").append(f.isDirectory())
                    .append(",\"size\":").append(f.isDirectory() ? 0 : f.length())
                    .append(",\"mtime\":").append(f.lastModified())
                    .append(",\"time\":\"").append(new SimpleDateFormat("yyyy-MM-dd HH:mm", Locale.CHINA)
                            .format(new Date(f.lastModified()))).append("\"}");
        }
        sb.append("]}");
        writeJson(out, sb.toString());
    }

    private void serveDownload(OutputStream out, Map<String, String> params, String range) throws IOException {
        File f;
        try {
            f = resolve(params.get("p"));
        } catch (IOException e) {
            writeJson(out, "{\"error\":\"路径非法\"}");
            return;
        }
        if (!f.isFile()) {
            writeJson(out, "{\"error\":\"文件不存在\"}");
            return;
        }
        long total = f.length();
        long start = 0;
        boolean partial = false;
        if (range != null && range.startsWith("bytes=")) {
            String r = range.substring(6).trim();
            int dash = r.indexOf('-');
            if (dash > 0) {
                try {
                    start = Long.parseLong(r.substring(0, dash).trim());
                } catch (NumberFormatException ignored) {
                }
            } else if (dash == 0 && r.length() > 1) {
                try {
                    long suffix = Long.parseLong(r.substring(1).trim());
                    if (suffix > 0) {
                        start = Math.max(0, total - suffix);
                    }
                } catch (NumberFormatException ignored) {
                }
            }
            partial = start > 0 && start < total;
            if (start >= total) {
                start = 0;
            }
        }
        long len = total - start;
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(partial ? "206 Partial Content" : "200 OK").append("\r\n");
        h.append("Content-Type: application/octet-stream\r\n");
        h.append("Content-Length: ").append(len).append("\r\n");
        h.append("Accept-Ranges: bytes\r\n");
        if (partial) {
            h.append("Content-Range: bytes ").append(start).append('-').append(total - 1)
                    .append('/').append(total).append("\r\n");
        }
        h.append("Content-Disposition: attachment; filename*=UTF-8''").append(encode(f.getName())).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        RandomAccessFile raf = null;
        try {
            raf = new RandomAccessFile(f, "r");
            raf.seek(start);
            byte[] buf = new byte[65536];
            long left = len;
            while (left > 0) {
                int n = raf.read(buf, 0, (int) Math.min(buf.length, left));
                if (n <= 0) {
                    break;
                }
                out.write(buf, 0, n);
                left -= n;
            }
            out.flush();
        } finally {
            closeQuietly(raf);
        }
    }

    private void serveUpload(InputStream in, OutputStream out, Map<String, String> heads,
                             Map<String, String> params) throws IOException {
        File dir = resolve(params.get("p"));
        String name = safeName(params.get("name"));
        if (name.isEmpty()) {
            writeJson(out, "{\"error\":\"缺少文件名\"}");
            return;
        }
        if (!dir.isDirectory() && !dir.mkdirs()) {
            writeJson(out, "{\"error\":\"目录不可写\"}");
            return;
        }
        long len = -1;
        String cl = heads.get("content-length");
        if (cl != null) {
            try {
                len = Long.parseLong(cl.trim());
            } catch (NumberFormatException ignored) {
            }
        }
        File tmp = new File(dir, name + ".uploading");
        File dst = new File(dir, name);
        FileOutputStream fos = null;
        try {
            fos = new FileOutputStream(tmp);
            byte[] buf = new byte[65536];
            long left = len;
            while (len < 0 || left > 0) {
                int want = len < 0 ? buf.length : (int) Math.min(buf.length, left);
                int n = in.read(buf, 0, want);
                if (n <= 0) {
                    break;
                }
                fos.write(buf, 0, n);
                left -= n;
            }
            fos.flush();
        } finally {
            closeQuietly(fos);
        }
        if (dst.exists()) {
            //noinspection ResultOfMethodCallIgnored
            dst.delete();
        }
        if (!tmp.renameTo(dst)) {
            writeJson(out, "{\"error\":\"保存失败，可能是存储权限不足\"}");
            return;
        }
        writeJson(out, "{\"ok\":true,\"name\":\"" + esc(name) + "\",\"size\":" + dst.length() + "}");
    }

    private void serveMkdir(OutputStream out, Map<String, String> params) throws IOException {
        File dir = resolve(params.get("p"));
        String name = safeName(params.get("name"));
        if (name.isEmpty()) {
            writeJson(out, "{\"error\":\"名称非法\"}");
            return;
        }
        File target = new File(dir, name);
        if (target.exists()) {
            writeJson(out, "{\"error\":\"同名文件已存在\"}");
            return;
        }
        writeJson(out, target.mkdirs() ? "{\"ok\":true}" : "{\"error\":\"新建失败，可能是存储权限不足\"}");
    }

    private void serveRename(OutputStream out, Map<String, String> params) throws IOException {
        File src = resolve(params.get("p"));
        String name = safeName(params.get("name"));
        if (!src.exists()) {
            writeJson(out, "{\"error\":\"文件不存在\"}");
            return;
        }
        if (name.isEmpty()) {
            writeJson(out, "{\"error\":\"名称非法\"}");
            return;
        }
        File dst = new File(src.getParentFile(), name);
        if (dst.exists() && !dst.getAbsolutePath().equals(src.getAbsolutePath())) {
            writeJson(out, "{\"error\":\"同名文件已存在\"}");
            return;
        }
        writeJson(out, src.renameTo(dst) ? "{\"ok\":true}" : "{\"error\":\"重命名失败\"}");
    }

    private void serveDelete(OutputStream out, Map<String, String> params) throws IOException {
        File f = resolve(params.get("p"));
        if (!f.exists()) {
            writeJson(out, "{\"error\":\"文件不存在\"}");
            return;
        }
        if (f.getAbsolutePath().equals(root.getAbsolutePath())) {
            writeJson(out, "{\"error\":\"不能删除共享根目录\"}");
            return;
        }
        writeJson(out, deleteRecursive(f) ? "{\"ok\":true}" : "{\"error\":\"删除失败\"}");
    }

    private static boolean deleteRecursive(File f) {
        if (f == null || !f.exists()) {
            return true;
        }
        if (f.isDirectory()) {
            File[] children = f.listFiles();
            if (children != null) {
                for (File c : children) {
                    if (!deleteRecursive(c)) {
                        return false;
                    }
                }
            }
        }
        //noinspection ResultOfMethodCallIgnored
        return f.delete();
    }

    // ------------------------------------------------------------ 工具

    private File resolve(String rel) throws IOException {
        String p = rel == null ? "" : rel.trim();
        while (p.startsWith("/")) {
            p = p.substring(1);
        }
        if (p.contains("..")) {
            throw new IOException("非法路径");
        }
        File f = p.isEmpty() ? root : new File(root, p);
        String canonRoot = root.getCanonicalPath();
        String canon = f.getCanonicalPath();
        if (!canon.equals(canonRoot) && !canon.startsWith(canonRoot + File.separator)) {
            throw new IOException("非法路径");
        }
        return f;
    }

    private String relative(File f) throws IOException {
        String canonRoot = root.getCanonicalPath();
        String canon = f.getCanonicalPath();
        if (canon.equals(canonRoot)) {
            return "";
        }
        String r = canon.substring(canonRoot.length());
        while (r.startsWith(File.separator)) {
            r = r.substring(1);
        }
        return r.replace(File.separatorChar, '/');
    }

    private static String parentOf(String rel) {
        if (rel == null || rel.isEmpty()) {
            return "";
        }
        int i = rel.lastIndexOf('/');
        return i < 0 ? "" : rel.substring(0, i);
    }

    private static String safeName(String raw) {
        if (raw == null) {
            return "";
        }
        String s = raw.trim();
        if (s.isEmpty() || ".".equals(s) || "..".equals(s)) {
            return "";
        }
        s = s.replace('/', '_').replace('\\', '_').replace('\n', '_').replace('\r', '_').replace('\u0000', '_');
        if (s.length() > 120) {
            s = s.substring(0, 120);
        }
        return s;
    }

    private static Map<String, String> readHeaders(InputStream in) throws IOException {
        Map<String, String> map = new HashMap<>();
        while (true) {
            String line = readLine(in);
            if (line == null || line.isEmpty()) {
                break;
            }
            int i = line.indexOf(':');
            if (i > 0) {
                map.put(line.substring(0, i).trim().toLowerCase(Locale.US), line.substring(i + 1).trim());
            }
        }
        return map;
    }

    private static String readLine(InputStream in) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') {
                break;
            }
            if (c == '\r') {
                continue;
            }
            bo.write(c);
            if (bo.size() > 8192) {
                break;
            }
        }
        if (c == -1 && bo.size() == 0) {
            return null;
        }
        return new String(bo.toByteArray(), "UTF-8");
    }

    private static Map<String, String> parseQuery(String query) {
        Map<String, String> map = new HashMap<>();
        if (query == null || query.isEmpty()) {
            return map;
        }
        String[] pairs = query.split("&");
        for (String pair : pairs) {
            if (pair.isEmpty()) {
                continue;
            }
            int i = pair.indexOf('=');
            String k = i < 0 ? pair : pair.substring(0, i);
            String v = i < 0 ? "" : pair.substring(i + 1);
            map.put(decode(k), decode(v));
        }
        return map;
    }

    private static String decode(String s) {
        try {
            return URLDecoder.decode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String encode(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8").replace("+", "%20");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    private static String esc(String s) {
        if (s == null) {
            return "";
        }
        StringBuilder sb = new StringBuilder(s.length() + 16);
        for (int i = 0; i < s.length(); i++) {
            char c = s.charAt(i);
            switch (c) {
                case '"':
                    sb.append("\\\"");
                    break;
                case '\\':
                    sb.append("\\\\");
                    break;
                case '\n':
                    sb.append("\\n");
                    break;
                case '\r':
                    sb.append("\\r");
                    break;
                case '\t':
                    sb.append("\\t");
                    break;
                default:
                    if (c < 0x20) {
                        sb.append(String.format(Locale.US, "\\u%04x", (int) c));
                    } else {
                        sb.append(c);
                    }
            }
        }
        return sb.toString();
    }

    private static void writeJson(OutputStream out, String json) throws IOException {
        writeBytes(out, 200, "application/json; charset=utf-8", json.getBytes("UTF-8"));
    }

    private static void writeText(OutputStream out, int code, String type, String text) throws IOException {
        writeBytes(out, code, type, text.getBytes("UTF-8"));
    }

    private static void writeBytes(OutputStream out, int code, String type, byte[] body) throws IOException {
        StringBuilder h = new StringBuilder();
        h.append("HTTP/1.1 ").append(code).append(' ').append(code == 200 ? "OK" : String.valueOf(code)).append("\r\n");
        h.append("Content-Type: ").append(type).append("\r\n");
        h.append("Content-Length: ").append(body == null ? 0 : body.length).append("\r\n");
        h.append("Cache-Control: no-store\r\n");
        h.append("Access-Control-Allow-Origin: *\r\n");
        h.append("Access-Control-Allow-Methods: GET,PUT,POST,OPTIONS\r\n");
        h.append("Access-Control-Allow-Headers: *\r\n");
        h.append("Connection: close\r\n\r\n");
        out.write(h.toString().getBytes("UTF-8"));
        if (body != null && body.length > 0) {
            out.write(body);
        }
        out.flush();
    }

    private static byte[] readAll(InputStream is) throws IOException {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = is.read(buf)) > 0) {
            bo.write(buf, 0, n);
        }
        return bo.toByteArray();
    }

    private static void closeQuietly(Object closeable) {
        try {
            if (closeable == null) {
                return;
            }
            if (closeable instanceof Socket) {
                ((Socket) closeable).close();
            } else if (closeable instanceof ServerSocket) {
                ((ServerSocket) closeable).close();
            } else if (closeable instanceof InputStream) {
                ((InputStream) closeable).close();
            } else if (closeable instanceof OutputStream) {
                ((OutputStream) closeable).close();
            } else if (closeable instanceof RandomAccessFile) {
                ((RandomAccessFile) closeable).close();
            }
        } catch (Exception ignored) {
        }
    }
}
