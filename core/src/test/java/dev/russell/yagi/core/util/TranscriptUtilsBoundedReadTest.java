package dev.russell.yagi.core.util;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.fail;

import org.junit.Test;

import java.io.IOException;

import okhttp3.ResponseBody;
import okio.Buffer;

public class TranscriptUtilsBoundedReadTest {

    /** A body that does not say how long it is, like a chunked response. */
    private static ResponseBody unannounced(String text) {
        return ResponseBody.create(new Buffer().writeUtf8(text), null, -1L);
    }

    @Test
    public void aBodyWithinTheLimitIsReadWhole() throws IOException {
        assertEquals("héllo", TranscriptUtils.readBounded(unannounced("héllo"), 16));
        assertEquals("12345678", TranscriptUtils.readBounded(unannounced("12345678"), 8));
    }

    @Test
    public void aBodyOverTheLimitIsRefusedEvenWithoutAnAnnouncedLength() {
        try {
            TranscriptUtils.readBounded(unannounced("123456789"), 8);
            fail("expected the body to be refused");
        } catch (IOException expected) {
            // refused
        }
    }
}
