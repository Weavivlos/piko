package app.morphe.extension.newx.grok;

import static org.junit.Assert.assertEquals;

import org.junit.Test;

public class GrokPostOptionTest {
    @Test
    public void opensXsGrokWithThePostLink() {
        // The in-app deep link verified on S11 (12.43): X's Grok screen with the link in the input.
        assertEquals("https://x.com/i/grok?text=https%3A%2F%2Fx.com%2Fi%2Fstatus%2F1866000000000000000",
                GrokPostOption.grokUrl("1866000000000000000"));
    }

    @Test
    public void labels() {
        assertEquals("Grokに聞く", GrokPostOption.label(true));
        assertEquals("Ask Grok", GrokPostOption.label(false));
    }
}
