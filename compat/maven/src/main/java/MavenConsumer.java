import fluxo.io.rad.Rad;
import fluxo.io.rad.RandomAccessData;
import fluxo.io.rad.okio.RadOkio;
import java.io.File;
import java.nio.file.Files;
import java.util.Arrays;
import okio.Okio;

/** Reads through the core and an adapter, so a missing or mismatched artifact fails the run. */
public class MavenConsumer {
  public static void main(String[] args) throws Exception {
    byte[] data = {1, 2, 3, 4, 5, 6, 7, 8};
    File file = File.createTempFile("fluxo-io-consumer", ".bin");
    try {
      Files.write(file.toPath(), data);
      try (RandomAccessData fromFile = RandomAccessData.open(file);
          RandomAccessData fromPath = RandomAccessData.open(file.toPath());
          RandomAccessData fromBytes = Rad.forArray(data)) {
        for (RandomAccessData rad : Arrays.asList(fromFile, fromPath, fromBytes)) {
          expect(new byte[] {3, 4, 5}, rad.slice(2, 3).readAllBytes());
          expect(new byte[] {7, 8}, Okio.buffer(RadOkio.source(rad, 6)).readByteArray());
        }
      }
    } finally {
      Files.delete(file.toPath());
    }
    System.out.println("Maven consumer passed on Java " + System.getProperty("java.version"));
  }

  private static void expect(byte[] expected, byte[] actual) {
    if (!Arrays.equals(expected, actual)) {
      throw new AssertionError(Arrays.toString(expected) + " != " + Arrays.toString(actual));
    }
  }
}
