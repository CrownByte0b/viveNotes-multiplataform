import ai.onnxruntime.*;

import java.nio.FloatBuffer;
import java.util.*;

/**
 * Loads a plugin execution provider into the app's own CPU ORT jar (1.32.0) and times
 * PP-DocLayoutV3 and the PP-OCRv6 detector on it, against the CPU.
 * usage: GpuProbe <plugin.so> <regName> <layout.onnx> <det.onnx> [preload.so ...]
 */
public class GpuProbe {
    public static void main(String[] args) throws Exception {
        for (int i = 4; i < args.length; i++) System.load(args[i]);
        OrtEnvironment env = OrtEnvironment.getEnvironment();
        System.out.println("ORT " + env.getVersion() + " built-in providers " + OrtEnvironment.getAvailableProviders());
        long t0 = System.nanoTime();
        env.registerExecutionProviderLibrary(args[1], args[0]);
        System.out.printf("registered %s in %.0f ms%n", args[1], (System.nanoTime() - t0) / 1e6);
        List<OrtEpDevice> gpu = new ArrayList<>();
        for (OrtEpDevice d : env.getEpDevices()) {
            System.out.println("  " + d.getEpName() + " | " + d.getDevice().getType() + " vendor=0x"
                + Integer.toHexString(d.getDevice().getVendorId()) + " " + d.getDevice().getMetadata());
            if (d.getDevice().getType() == OrtHardwareDevice.OrtHardwareDeviceType.GPU && gpu.isEmpty()) gpu.add(d);
        }
        if (gpu.isEmpty()) throw new IllegalStateException("no GPU device from the plugin");

        float[] image = new float[3 * 800 * 800];
        Random random = new Random(1);
        for (int i = 0; i < image.length; i++) image[i] = random.nextFloat();
        float[] det = new float[3 * 704 * 960];
        for (int i = 0; i < det.length; i++) det[i] = random.nextFloat() * 2 - 1;

        for (String where : new String[] {"cpu", "gpu"}) {
            try (OrtSession.SessionOptions options = new OrtSession.SessionOptions()) {
                options.setOptimizationLevel(OrtSession.SessionOptions.OptLevel.ALL_OPT);
                options.setIntraOpNumThreads(4);
                if (where.equals("gpu")) options.addExecutionProvider(gpu, Map.of());
                long c = System.nanoTime();
                try (OrtSession layout = env.createSession(args[2], options);
                     OrtSession detector = env.createSession(args[3], options)) {
                    double create = (System.nanoTime() - c) / 1e6;
                    Map<String, OnnxTensor> feeds = Map.of(
                        "im_shape", OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[] {800, 800}), new long[] {1, 2}),
                        "image", OnnxTensor.createTensor(env, FloatBuffer.wrap(image), new long[] {1, 3, 800, 800}),
                        "scale_factor", OnnxTensor.createTensor(env, FloatBuffer.wrap(new float[] {1, 1}), new long[] {1, 2}));
                    OnnxTensor detInput = OnnxTensor.createTensor(env, FloatBuffer.wrap(det), new long[] {1, 3, 704, 960});
                    double[] l = time(() -> layout.run(feeds).close(), 10);
                    double[] d = time(() -> detector.run(Map.of("x", detInput)).close(), 20);
                    float firstScore;
                    try (OrtSession.Result r = layout.run(feeds)) {
                        firstScore = ((float[][]) r.get(0).getValue())[0][1];
                    }
                    System.out.printf("%s: create both %.0f ms | layout first %.1f warm %.1f ms | det first %.1f warm %.1f ms | layout row0 score %.4f%n",
                        where, create, l[0], l[1], d[0], d[1], firstScore);
                    feeds.values().forEach(OnnxTensor::close);
                    detInput.close();
                }
            }
        }
    }

    interface Run { void run() throws Exception; }

    static double[] time(Run run, int n) throws Exception {
        long a = System.nanoTime();
        run.run();
        double first = (System.nanoTime() - a) / 1e6;
        double[] t = new double[n];
        for (int i = 0; i < n; i++) {
            long s = System.nanoTime();
            run.run();
            t[i] = (System.nanoTime() - s) / 1e6;
        }
        Arrays.sort(t);
        return new double[] {first, t[n / 2]};
    }
}
