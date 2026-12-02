package cz.itsmisanek.aapsbuilder;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

import java.util.Arrays;
import java.util.Collections;

public class SignatureCheckTest {
    @Test
    public void sameKey() {
        assertEquals(SignatureCheck.Result.SAME,
                SignatureCheck.compare(Collections.singletonList("AB:CD"), Collections.singletonList("abcd"), false));
    }

    @Test
    public void otherKey() {
        assertEquals(SignatureCheck.Result.DIFFERENT,
                SignatureCheck.compare(Collections.singletonList("aa"), Collections.singletonList("bb"), false));
    }

    @Test
    public void rotatedKeyWithHistoryIsAccepted() {
        assertEquals(SignatureCheck.Result.SAME,
                SignatureCheck.compare(Collections.singletonList("old"), Arrays.asList("old", "new"), false));
    }

    @Test
    public void firstInstallCannotBeCompared() {
        assertEquals(SignatureCheck.Result.UNKNOWN,
                SignatureCheck.compare(Collections.emptyList(), Collections.singletonList("aa"), false));
    }

    @Test
    public void multipleSignersMustAllMatch() {
        assertEquals(SignatureCheck.Result.DIFFERENT,
                SignatureCheck.compare(Arrays.asList("a", "b"), Arrays.asList("a", "c"), true));
    }
}
