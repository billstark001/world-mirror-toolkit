package dev.worldmirror.toolkit.gui;

import static org.junit.jupiter.api.Assertions.*;

import java.awt.Container;
import java.util.Arrays;
import java.util.stream.Stream;
import javax.swing.*;
import org.junit.jupiter.api.Test;

class RecoveryPanelTest {
    @Test
    void requiresPreviewAndStartsWithoutEstimates() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            var replay = new ReplayRepairPanel();
            assertTrue(button(replay, "Preview").isEnabled());
            assertFalse(button(replay, "Create repaired copy").isEnabled());
            assertFalse(button(replay, "Estimate").isSelected());
            button(replay, "Estimate").doClick(0);
            assertFalse(button(replay, "Create repaired copy").isEnabled());
            var dh = new DhPanel();
            assertTrue(button(dh, "Inspect").isEnabled());
            assertTrue(button(dh, "Compare").isEnabled());
            assertTrue(button(dh, "Prepare new instance").isEnabled());
        });
    }

    private static AbstractButton button(Container panel, String prefix) {
        return controls(panel)
                .filter(AbstractButton.class ::isInstance)
                .map(AbstractButton.class ::cast)
                .filter(button -> button.getText() != null && button.getText().startsWith(prefix))
                .findFirst()
                .orElseThrow();
    }

    private static Stream<Container> controls(Container parent) {
        return Stream.concat(Stream.of(parent),
                Arrays.stream(parent.getComponents())
                        .filter(Container.class ::isInstance)
                        .map(Container.class ::cast)
                        .flatMap(RecoveryPanelTest::controls));
    }
}
