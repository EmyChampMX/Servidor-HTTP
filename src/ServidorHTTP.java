import java.io.*;
import java.net.*;
import java.nio.charset.StandardCharsets;
import java.nio.file.*;
import java.text.SimpleDateFormat;
import java.util.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;


public class ServidorHTTP {

    public static final int PUERTO = 8000;
    public static final int MAX_CLIENTES = 100;      
    public static final int TAM_COLA = 50;           
    public static final String RAIZ = "www";         

    private static final AtomicInteger activos = new AtomicInteger(0);
    private static final AtomicInteger atendidos = new AtomicInteger(0);

    
    private static final Map<String, String> MIME = new HashMap<>();
    static {
        MIME.put("html", "text/html; charset=UTF-8");
        MIME.put("txt",  "text/plain; charset=UTF-8");
        MIME.put("json", "application/json; charset=UTF-8");
        MIME.put("jpg",  "image/jpeg");
        MIME.put("pdf",  "application/pdf");
    }

    public static String tipoMime(String nombre) {
        int p = nombre.lastIndexOf('.');
        if (p == -1) return "application/octet-stream";
        String ext = nombre.substring(p + 1).toLowerCase();
        return MIME.getOrDefault(ext, "application/octet-stream");
    }

    
    public static void main(String[] args) throws IOException {
        int puerto = args.length > 0 ? Integer.parseInt(args[0]) : PUERTO;
        Files.createDirectories(Paths.get(RAIZ));

        
        ThreadPoolExecutor pool = new ThreadPoolExecutor(
                MAX_CLIENTES, MAX_CLIENTES,
                0L, TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(TAM_COLA));

        try (ServerSocket ss = new ServerSocket(puerto)) {
            System.out.println("Servidor HTTP escuchando en http://localhost:" + puerto);
            System.out.println("Pool de " + MAX_CLIENTES + " hilos, cola de " + TAM_COLA
                    + ", raíz: " + Paths.get(RAIZ).toAbsolutePath());

            while (true) {
                Socket cliente = ss.accept();
                try {
                    pool.execute(new Manejador(cliente));
                } catch (RejectedExecutionException e) {
                    // Pool y cola llenos: se rechaza la conexión con 503.
                    System.out.println("[!] Servidor saturado, rechazando "
                            + cliente.getRemoteSocketAddress());
                    try (OutputStream os = cliente.getOutputStream()) {
                        byte[] cuerpo = paginaError(503, "Service Unavailable",
                                "El servidor alcanzó su máximo de " + MAX_CLIENTES
                                        + " clientes concurrentes. Intenta más tarde.");
                        enviarRespuesta(os, 503, "Service Unavailable",
                                "text/html; charset=UTF-8", cuerpo, true, Map.of("Retry-After", "5"));
                    } catch (IOException ignored) {
                    } finally {
                        cliente.close();
                    }
                }
            }
        }
    }

    
    static class Manejador implements Runnable {
        private final Socket socket;

        Manejador(Socket s) { this.socket = s; }

        @Override
        public void run() {
            int n = activos.incrementAndGet();
            String hilo = Thread.currentThread().getName();
            try (Socket s = socket;
                 InputStream in = new BufferedInputStream(s.getInputStream());
                 OutputStream out = new BufferedOutputStream(s.getOutputStream())) {

                s.setSoTimeout(15000);
                Peticion p = Peticion.leer(in);
                if (p == null) return;

                System.out.printf("[%s] %s | activos=%d | %s %s%n",
                        hilo, s.getRemoteSocketAddress(), n, p.metodo, p.ruta);

                switch (p.metodo) {
                    case "GET":    get(p, out, true);  break;
                    case "HEAD":   get(p, out, false); break;
                    case "POST":   post(p, out);       break;
                    case "PUT":    put(p, out);        break;
                    case "DELETE": delete(p, out);     break;
                    default:
                        enviarRespuesta(out, 501, "Not Implemented", "text/html; charset=UTF-8",
                                paginaError(501, "Not Implemented",
                                        "Método " + p.metodo + " no soportado."), true,
                                Map.of("Allow", "GET, HEAD, POST, PUT, DELETE"));
                }
                out.flush();
            } catch (SocketTimeoutException e) {
                System.out.println("[" + hilo + "] Timeout de lectura");
            } catch (Exception e) {
                System.out.println("[" + hilo + "] Error: " + e.getMessage());
            } finally {
                activos.decrementAndGet();
                atendidos.incrementAndGet();
            }
        }

        
        private void get(Peticion p, OutputStream out, boolean conCuerpo) throws IOException {
            // Endpoints especiales
            if (p.ruta.equals("/estado")) {
                String json = String.format(
                        "{\"activos\": %d, \"atendidos\": %d, \"maxClientes\": %d, \"fecha\": \"%s\"}",
                        activos.get(), atendidos.get(), MAX_CLIENTES, new Date());
                enviarRespuesta(out, 200, "OK", "application/json; charset=UTF-8",
                        json.getBytes(StandardCharsets.UTF_8), conCuerpo, null);
                return;
            }
            if (p.ruta.equals("/lento")) {   // útil para probar la concurrencia
                long ms = Long.parseLong(p.query.getOrDefault("ms", "3000"));
                try { Thread.sleep(ms); } catch (InterruptedException ignored) { }
                enviarRespuesta(out, 200, "OK", "text/plain; charset=UTF-8",
                        ("Respondido tras " + ms + " ms por " + Thread.currentThread().getName())
                                .getBytes(StandardCharsets.UTF_8), conCuerpo, null);
                return;
            }
            if (!p.query.isEmpty() && p.ruta.equals("/formulario")) {
                enviarRespuesta(out, 200, "OK", "text/html; charset=UTF-8",
                        paginaParametros("GET", p.query), conCuerpo, null);
                return;
            }

            Path archivo = resolver(p.ruta);
            if (archivo == null) { prohibido(out); return; }
            if (Files.isDirectory(archivo)) archivo = archivo.resolve("index.html");

            if (!Files.exists(archivo)) {
                enviarRespuesta(out, 404, "Not Found", "text/html; charset=UTF-8",
                        paginaError(404, "Not Found", "El recurso " + p.ruta + " no existe."),
                        conCuerpo, null);
                return;
            }
            byte[] datos = Files.readAllBytes(archivo);
            enviarRespuesta(out, 200, "OK", tipoMime(archivo.getFileName().toString()),
                    datos, conCuerpo, null);
        }

        
        private void post(Peticion p, OutputStream out) throws IOException {
            String ct = p.headers.getOrDefault("content-type", "");
            if (ct.startsWith("application/x-www-form-urlencoded")) {
                Map<String, String> params = Peticion.parsearParametros(
                        new String(p.cuerpo, StandardCharsets.UTF_8));
                String linea = new SimpleDateFormat("yyyy-MM-dd HH:mm:ss").format(new Date())
                        + " " + params + System.lineSeparator();
                synchronized (ServidorHTTP.class) {
                    Files.write(Paths.get(RAIZ, "registros.txt"),
                            linea.getBytes(StandardCharsets.UTF_8),
                            StandardOpenOption.CREATE, StandardOpenOption.APPEND);
                }
                enviarRespuesta(out, 200, "OK", "text/html; charset=UTF-8",
                        paginaParametros("POST", params), true, null);
                return;
            }

            Path dir = resolver(p.ruta);
            if (dir == null) { prohibido(out); return; }
            // "/carpeta/" se trata como directorio aunque aún no exista
            if (!p.ruta.endsWith("/") && !Files.isDirectory(dir)) dir = dir.getParent();
            Files.createDirectories(dir);

            String ext = extensionDe(ct);
            String nombre = "recurso_" + System.currentTimeMillis() + "_"
                    + atendidos.get() + ext;
            Path nuevo = dir.resolve(nombre);
            Files.write(nuevo, p.cuerpo);

            String ubicacion = "/" + Paths.get(RAIZ).toAbsolutePath().normalize()
                    .relativize(nuevo.toAbsolutePath().normalize()).toString().replace('\\', '/');
            String json = "{\"mensaje\": \"Recurso creado\", \"ubicacion\": \"" + ubicacion
                    + "\", \"bytes\": " + p.cuerpo.length + "}";
            enviarRespuesta(out, 201, "Created", "application/json; charset=UTF-8",
                    json.getBytes(StandardCharsets.UTF_8), true, Map.of("Location", ubicacion));
        }

        
        private void put(Peticion p, OutputStream out) throws IOException {
            Path archivo = resolver(p.ruta);
            if (archivo == null || p.ruta.endsWith("/")) { prohibido(out); return; }
            if (Files.isDirectory(archivo)) {
                enviarRespuesta(out, 409, "Conflict", "text/html; charset=UTF-8",
                        paginaError(409, "Conflict", "La ruta es un directorio."), true, null);
                return;
            }
            boolean existia = Files.exists(archivo);
            Files.createDirectories(archivo.getParent());
            Files.write(archivo, p.cuerpo);

            int codigo = existia ? 200 : 201;
            String json = "{\"mensaje\": \"Recurso " + (existia ? "actualizado" : "creado")
                    + "\", \"ruta\": \"" + p.ruta + "\", \"bytes\": " + p.cuerpo.length + "}";
            enviarRespuesta(out, codigo, existia ? "OK" : "Created",
                    "application/json; charset=UTF-8", json.getBytes(StandardCharsets.UTF_8),
                    true, existia ? null : Map.of("Location", p.ruta));
        }

        
        private void delete(Peticion p, OutputStream out) throws IOException {
            Path archivo = resolver(p.ruta);
            if (archivo == null || archivo.equals(Paths.get(RAIZ).toAbsolutePath().normalize())) {
                prohibido(out); return;
            }
            if (!Files.exists(archivo)) {
                enviarRespuesta(out, 404, "Not Found", "text/html; charset=UTF-8",
                        paginaError(404, "Not Found", "El recurso " + p.ruta + " no existe."),
                        true, null);
                return;
            }
            try {
                Files.delete(archivo);
            } catch (DirectoryNotEmptyException e) {
                enviarRespuesta(out, 409, "Conflict", "text/html; charset=UTF-8",
                        paginaError(409, "Conflict", "El directorio no está vacío."), true, null);
                return;
            }
            String json = "{\"mensaje\": \"Recurso eliminado\", \"ruta\": \"" + p.ruta + "\"}";
            enviarRespuesta(out, 200, "OK", "application/json; charset=UTF-8",
                    json.getBytes(StandardCharsets.UTF_8), true, null);
        }

        private void prohibido(OutputStream out) throws IOException {
            enviarRespuesta(out, 403, "Forbidden", "text/html; charset=UTF-8",
                    paginaError(403, "Forbidden", "Acceso denegado."), true, null);
        }
    }

    
    static Path resolver(String ruta) {
        Path raiz = Paths.get(RAIZ).toAbsolutePath().normalize();
        String rel = ruta.replaceFirst("^[/\\\\]+", "");  
        Path p = raiz.resolve(rel).normalize();
        return p.startsWith(raiz) ? p : null;
    }

    static String extensionDe(String contentType) {
        String base = contentType.split(";")[0].trim().toLowerCase();
        for (Map.Entry<String, String> e : MIME.entrySet()) {
            if (e.getValue().split(";")[0].equals(base)) return "." + e.getKey();
        }
        return ".bin";
    }

    static void enviarRespuesta(OutputStream out, int codigo, String texto, String tipo,
                                byte[] cuerpo, boolean conCuerpo, Map<String, String> extra)
            throws IOException {
        StringBuilder sb = new StringBuilder();
        sb.append("HTTP/1.1 ").append(codigo).append(' ').append(texto).append("\r\n");
        sb.append("Server: ServidorHTTP-Redes2\r\n");
        sb.append("Date: ").append(fechaHttp()).append("\r\n");
        sb.append("Content-Type: ").append(tipo).append("\r\n");
        sb.append("Content-Length: ").append(cuerpo.length).append("\r\n");
        sb.append("Connection: close\r\n");
        if (extra != null) extra.forEach((k, v) -> sb.append(k).append(": ").append(v).append("\r\n"));
        sb.append("\r\n");
        out.write(sb.toString().getBytes(StandardCharsets.ISO_8859_1));
        if (conCuerpo) out.write(cuerpo);
        out.flush();
    }

    static String fechaHttp() {
        SimpleDateFormat f = new SimpleDateFormat("EEE, dd MMM yyyy HH:mm:ss 'GMT'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("GMT"));
        return f.format(new Date());
    }

    static String escapar(String s) {
        return s.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;").replace("\"", "&quot;");
    }

   
    static final String ESTILO = "<style>"
            + "body{font-family:system-ui,sans-serif;background:#eef3fb;color:#1d2430;margin:0}"
            + "main{max-width:760px;margin:24px auto;padding:16px;background:#fff;border-radius:8px;"
            + "box-shadow:0 1px 3px rgba(0,0,0,.08)}"
            + "h1{color:#1f4e8c}"
            + "table{border-collapse:collapse;width:100%}"
            + "th,td{border:1px solid #c9d3e3;padding:6px;text-align:left}"
            + "th{background:#1f4e8c;color:#fff}"
            + "a{color:#1f4e8c}"
            + "</style>";

    static byte[] paginaError(int codigo, String texto, String detalle) {
        String html = "<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>" + codigo + " "
                + texto + "</title>" + ESTILO + "</head><body>"
                + "<main><h1>" + codigo + " " + texto + "</h1><p>" + escapar(detalle)
                + "</p><p><a href=\"/\">Volver al inicio</a></p></main></body></html>";
        return html.getBytes(StandardCharsets.UTF_8);
    }

    static byte[] paginaParametros(String metodo, Map<String, String> params) {
        StringBuilder sb = new StringBuilder();
        sb.append("<!DOCTYPE html><html><head><meta charset=\"UTF-8\"><title>Parámetros</title>")
          .append(ESTILO).append("</head><body><main>")
          .append("<h1>Parámetros recibidos por ").append(metodo).append("</h1><table>")
          .append("<tr><th>Nombre</th><th>Valor</th></tr>");
        params.forEach((k, v) -> sb.append("<tr><td>").append(escapar(k)).append("</td><td>")
                .append(escapar(v)).append("</td></tr>"));
        sb.append("</table><p><a href=\"/\">Volver al inicio</a></p></main></body></html>");
        return sb.toString().getBytes(StandardCharsets.UTF_8);
    }
}
