import java.io.*;
import java.net.URLDecoder;
import java.nio.charset.StandardCharsets;
import java.util.*;

public class Peticion {
    public String metodo;
    public String ruta;
    public String version;
    public Map<String, String> query = new LinkedHashMap<>();
    public Map<String, String> headers = new HashMap<>();
    public byte[] cuerpo = new byte[0];

    public static Peticion leer(InputStream in) throws IOException {
        String linea = leerLinea(in);
        if (linea == null || linea.isEmpty()) return null;

        Peticion p = new Peticion();
        String[] partes = linea.split(" ");
        if (partes.length < 2) return null;
        p.metodo = partes[0].toUpperCase();
        String url = partes[1];
        p.version = partes.length > 2 ? partes[2] : "HTTP/1.0";

        int q = url.indexOf('?');
        if (q != -1) {
            p.query = parsearParametros(url.substring(q + 1));
            url = url.substring(0, q);
        }
        p.ruta = URLDecoder.decode(url, StandardCharsets.UTF_8);

        String h;
        while ((h = leerLinea(in)) != null && !h.isEmpty()) {
            int dp = h.indexOf(':');
            if (dp > 0) p.headers.put(h.substring(0, dp).trim().toLowerCase(), h.substring(dp + 1).trim());
        }

        String cl = p.headers.get("content-length");
        if (cl != null) {
            int largo = Integer.parseInt(cl);
            p.cuerpo = in.readNBytes(largo);
        }
        return p;
    }

    private static String leerLinea(InputStream in) throws IOException {
        ByteArrayOutputStream buf = new ByteArrayOutputStream();
        int c;
        while ((c = in.read()) != -1) {
            if (c == '\n') break;
            if (c != '\r') buf.write(c);
        }
        if (c == -1 && buf.size() == 0) return null;
        return buf.toString(StandardCharsets.ISO_8859_1);
    }

    public static Map<String, String> parsearParametros(String s) {
        Map<String, String> m = new LinkedHashMap<>();
        for (String par : s.split("&")) {
            if (par.isEmpty()) continue;
            int i = par.indexOf('=');
            String k = i == -1 ? par : par.substring(0, i);
            String v = i == -1 ? "" : par.substring(i + 1);
            m.put(URLDecoder.decode(k, StandardCharsets.UTF_8), URLDecoder.decode(v, StandardCharsets.UTF_8));
        }
        return m;
    }
}
