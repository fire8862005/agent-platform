package quick.start.boot.agentplatform.springai;

import java.io.ByteArrayInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.imageio.ImageReader;
import javax.imageio.stream.MemoryCacheImageInputStream;
import org.springframework.ai.content.Media;
import org.springframework.util.MimeType;
import org.springframework.util.MimeTypeUtils;

final class RequestImage {

    private static final int MIB = 1024 * 1024;

    private static final int MAX_EDGE = 4096;

    private static final long MAX_PIXELS = 8_000_000L;

    private final byte[] bytes;

    private final MimeType mimeType;

    private RequestImage(byte[] bytes) {
        this.bytes = bytes.clone();
        this.mimeType = detect(this.bytes);
    }

    static List<RequestImage> append(List<RequestImage> images, byte[] bytes) {
        if (bytes == null || bytes.length == 0 || bytes.length > 5 * MIB) {
            throw new IllegalArgumentException("image must contain 1 byte to 5 MiB");
        }
        if (images.size() >= 4) {
            throw new IllegalArgumentException("a request accepts at most 4 images");
        }
        if (images.stream().mapToInt(image -> image.bytes.length).sum() + bytes.length > 10 * MIB) {
            throw new IllegalArgumentException("request images must not exceed 10 MiB in total");
        }
        var result = new ArrayList<>(images);
        result.add(new RequestImage(bytes));
        return List.copyOf(result);
    }

    Media toMedia() {
        return Media.builder().mimeType(mimeType).data(bytes.clone()).build();
    }

    private static MimeType detect(byte[] bytes) {
        try (var input = new MemoryCacheImageInputStream(new ByteArrayInputStream(bytes))) {
            var readers = ImageIO.getImageReaders(input);
            if (!readers.hasNext()) {
                throw new IllegalArgumentException("image must be PNG or JPEG");
            }
            var reader = readers.next();
            try {
                var type = supportedType(reader);
                reader.setInput(input, true, true);
                validateDimensions(reader.getWidth(0), reader.getHeight(0));
                reader.read(0);
                return type;
            }
            finally {
                reader.dispose();
            }
        }
        catch (IOException ex) {
            throw new IllegalArgumentException("image cannot be decoded", ex);
        }
    }

    private static MimeType supportedType(ImageReader reader) throws IOException {
        return switch (reader.getFormatName().toLowerCase(Locale.ROOT)) {
            case "png" -> MimeTypeUtils.IMAGE_PNG;
            case "jpeg" -> MimeTypeUtils.IMAGE_JPEG;
            default -> throw new IllegalArgumentException("image must be PNG or JPEG");
        };
    }

    private static void validateDimensions(int width, int height) {
        if (width < 1 || height < 1 || width > MAX_EDGE || height > MAX_EDGE || (long) width * height > MAX_PIXELS) {
            throw new IllegalArgumentException("image must not exceed 4096 pixels per edge or 8000000 pixels total");
        }
    }

}
