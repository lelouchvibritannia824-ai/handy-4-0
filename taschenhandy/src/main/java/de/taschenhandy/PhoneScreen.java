package de.taschenhandy;

import net.minecraft.client.gui.GuiGraphics;
import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.input.KeyEvent;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import org.lwjgl.glfw.GLFW;

/** Das grosse Handy in der Mitte, mit Mauszeiger bedienbar. */
public class PhoneScreen extends Screen {
    private EditBox text, code;
    private Phone.View built;
    private boolean builtLinked;
    private float scale = 1;
    private int left, top;

    public PhoneScreen() {
        super(Component.literal("Taschenhandy"));
    }

    @Override
    protected void init() {
        scale = Math.min(1.5f, (height - 60) / (float) (Phone.H + 8));
        left = Math.round((width - Phone.W * scale) / 2);
        top = 6;
        built = Phone.view;
        builtLinked = Net.linked();
        text = code = null;
        int y = top + Math.round((Phone.H + 6) * scale);
        if (Phone.view == Phone.View.CHAT) {
            text = field(y, 400, "Nachricht (Enter)");
        } else if (Phone.view == Phone.View.LINK && !Net.linked()) {
            text = field(y, 200, "https://adresse-vom-bot");
            text.setValue(Net.url());
            code = field(y + 18, 16, "Code (Enter)");
        }
    }

    private EditBox field(int y, int max, String hint) {
        EditBox box = new EditBox(font, width / 2 - 90, y, 180, 16, Component.literal(hint));
        box.setMaxLength(max);
        box.setHint(Component.literal(hint));
        addRenderableWidget(box);
        return box;
    }

    /** Solange getippt wird, laeuft man nicht. */
    public boolean isTyping() {
        return text != null && text.isFocused() || code != null && code.isFocused();
    }

    @Override
    public boolean keyPressed(KeyEvent event) {
        if (isTyping() && (event.key() == GLFW.GLFW_KEY_ENTER || event.key() == GLFW.GLFW_KEY_KP_ENTER)) {
            Phone.submit(text.getValue(), code == null ? "" : code.getValue());
            if (Phone.view == Phone.View.CHAT) text.setValue("");
            return true;
        }
        if (!isTyping() && TaschenhandyClient.open.matches(event)) {
            Handy.cycle(minecraft);
            return true;
        }
        return super.keyPressed(event);
    }

    @Override
    public boolean mouseClicked(MouseButtonEvent event, boolean doubleClick) {
        if (event.button() == 0) {
            double x = (event.x() - left) / scale, y = (event.y() - top) / scale;
            for (Phone.Hit h : Phone.hits()) {
                if (x >= h.x() && x < h.x() + h.w() && y >= h.y() && y < h.y() + h.h()) {
                    setFocused(null);
                    h.action().run();
                    return true;
                }
            }
        }
        if (super.mouseClicked(event, doubleClick)) return true;
        setFocused(null);
        return false;
    }

    @Override
    public void onClose() { // Esc: zurueck zum kleinen Handy
        Handy.mode = Handy.Mode.SMALL;
        super.onClose();
    }

    @Override
    public void renderBackground(GuiGraphics g, int mouseX, int mouseY, float delta) {}

    @Override
    public void render(GuiGraphics g, int mouseX, int mouseY, float delta) {
        if (built != Phone.view || builtLinked != Net.linked()) rebuildWidgets();
        g.pose().pushMatrix();
        g.pose().translate(left, top);
        g.pose().scale(scale, scale);
        g.fill(-5, -5, Phone.W + 5, Phone.H + 5, 0xFF52525B);
        g.fill(-4, -4, Phone.W + 4, Phone.H + 4, 0xFF09090B);
        // Maus waehlt aus
        double x = (mouseX - left) / scale, y = (mouseY - top) / scale;
        for (int i = 0; i < Phone.hits().size(); i++) {
            Phone.Hit h = Phone.hits().get(i);
            if (x >= h.x() && x < h.x() + h.w() && y >= h.y() && y < h.y() + h.h()) Phone.selected = i;
        }
        Phone.draw(new Canvas() {
            public void rect(int x, int y, int w, int h, int color) { g.fill(x, y, x + w, y + h, color); }
            public void text(String s, int x, int y, int color) { g.drawString(font, s, x, y, color, false); }
            public void image(Identifier id, int x, int y, int w, int h) {
                g.blit(RenderPipelines.GUI_TEXTURED, id, x, y, 0, 0, w, h, w, h);
            }
        });
        g.pose().popMatrix();
        super.render(g, mouseX, mouseY, delta);
    }

    @Override
    public boolean isPauseScreen() { return false; }
}
