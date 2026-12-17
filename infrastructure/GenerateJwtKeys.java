import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.StandardOpenOption;
import java.nio.file.attribute.PosixFilePermissions;
import java.security.KeyPairGenerator;
import java.util.Base64;

/** Generates development keys in a new directory. Run with java infrastructure/GenerateJwtKeys.java. */
public class GenerateJwtKeys {
    public static void main(String[] args) throws Exception {
        Path directory = Path.of(args.length == 0 ? ".keys" : args[0]);
        if (directory.getFileSystem().supportedFileAttributeViews().contains("posix")) {
            var permissions = PosixFilePermissions.fromString("rwx------");
            Files.createDirectory(directory, PosixFilePermissions.asFileAttribute(permissions));
        } else {
            Files.createDirectory(directory);
        }
        var generator = KeyPairGenerator.getInstance("RSA");
        generator.initialize(3072);
        var access = generator.generateKeyPair();
        write(directory.resolve("access-private.pem"), "PRIVATE KEY", access.getPrivate().getEncoded());
        write(directory.resolve("access-public.pem"), "PUBLIC KEY", access.getPublic().getEncoded());
        var refresh = generator.generateKeyPair();
        write(directory.resolve("refresh-private.pem"), "PRIVATE KEY", refresh.getPrivate().getEncoded());
    }

    private static void write(Path file, String type, byte[] key) throws Exception {
        String body = Base64.getMimeEncoder(64, new byte[] {'\n'}).encodeToString(key);
        Files.writeString(file, "-----BEGIN " + type + "-----\n" + body + "\n-----END " + type + "-----\n",
                StandardCharsets.US_ASCII, StandardOpenOption.CREATE_NEW);
    }
}
