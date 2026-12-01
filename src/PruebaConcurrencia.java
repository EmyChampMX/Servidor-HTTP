import java.io.*;
import java.net.*;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicInteger;


public class PruebaConcurrencia {
    public static void main(String[] args) throws Exception {
        int n = args.length > 0 ? Integer.parseInt(args[0]) : 150;
        int ms = args.length > 1 ? Integer.parseInt(args[1]) : 2000;
        int puerto = args.length > 2 ? Integer.parseInt(args[2]) : 8000;

        AtomicInteger ok = new AtomicInteger(), saturado = new AtomicInteger(), error = new AtomicInteger();
        ConcurrentLinkedQueue<Long> tiempos = new ConcurrentLinkedQueue<>();
        CountDownLatch listo = new CountDownLatch(n);
        ExecutorService ex = Executors.newFixedThreadPool(n);
        long t0 = System.currentTimeMillis();

        for (int i = 0; i < n; i++) {
            ex.execute(() -> {
                long ini = System.currentTimeMillis();
                try (Socket s = new Socket("localhost", puerto)) {
                    OutputStream os = s.getOutputStream();
                    os.write(("GET /lento?ms=" + ms + " HTTP/1.1\r\nHost: localhost\r\n\r\n").getBytes());
                    os.flush();
                    BufferedReader br = new BufferedReader(new InputStreamReader(s.getInputStream()));
                    String status = br.readLine();
                    if (status != null && status.contains(" 200 ")) ok.incrementAndGet();
                    else if (status != null && status.contains(" 503 ")) saturado.incrementAndGet();
                    else error.incrementAndGet();
                    tiempos.add(System.currentTimeMillis() - ini);
                } catch (IOException e) {
                    error.incrementAndGet();
                } finally {
                    listo.countDown();
                }
            });
        }
        listo.await();
        ex.shutdown();

        long total = System.currentTimeMillis() - t0;
        long max = tiempos.stream().mapToLong(Long::longValue).max().orElse(0);
        System.out.println("Clientes lanzados : " + n);
        System.out.println("200 OK            : " + ok.get());
        System.out.println("503 Saturado      : " + saturado.get());
        System.out.println("Errores           : " + error.get());
        System.out.println("Tiempo total (ms) : " + total);
        System.out.println("Respuesta más lenta (ms): " + max);
        System.out.println("-> Con pool de 100 y espera de " + ms + " ms, los clientes 101+ tardan ~"
                + (2 * ms) + " ms porque esperan a que se libere un hilo.");
    }
}
