/**
* On an 8-core server, an image-compression batch job takes 12s with 8 threads.
* Someone raises the pool to 500 threads expecting it to finish in ~0.2s.
* Instead, it takes 29s and burns ~500 MB extra RAM. Why?
**/

import java.util.List;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public class Cpu_Bound_Pool {

    public static void main(String[] args) throws InterruptedException {
        List<byte[]> images = List.of(new byte[1024], new byte[1024], new byte[1024]);

        // BAD: Oversized pool for CPU-bound work (causes 29s runtime & ~500 MB RAM):
        // ExecutorService badPool = Executors.newFixedThreadPool(500);

        // GOOD: Size thread pool to available CPU cores (N or N + 1).
        int cores = Runtime.getRuntime().availableProcessors(); // 8 on an 8-core server

        // Bounded queue + CallerRunsPolicy prevents unbounded image buffers in memory.
        ExecutorService cpuPool = new ThreadPoolExecutor(
                cores,
                cores,
                0L,
                TimeUnit.MILLISECONDS,
                new ArrayBlockingQueue<>(cores * 2),
                new ThreadPoolExecutor.CallerRunsPolicy());

        try {
            for (byte[] image : images) {
                cpuPool.submit(() -> compress(image));
            }
        } finally {
            cpuPool.shutdown();
            cpuPool.awaitTermination(1, TimeUnit.MINUTES);
        }
    }

    private static byte[] compress(byte[] image) {
        // CPU-bound compression logic
        return image;
    }
}
