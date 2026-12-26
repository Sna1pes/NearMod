package com.example.nearmod;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

public class NearModConfigScreen extends Screen {
    private static final int W = 240;
    private final Screen parent;
    private TextFieldWidget nickField;

    public NearModConfigScreen() { this(null); }

    public NearModConfigScreen(Screen parent) {
        super(Text.literal("NearMod — настройки"));
        this.parent = parent;
    }

    @Override
    protected void init() {
        int x = this.width / 2 - W / 2;
        int y = this.height / 2 - 40;

        nickField = new TextFieldWidget(this.textRenderer, x, y + 12, W, 20, Text.literal("Ник"));
        nickField.setMaxLength(32);
        nickField.setText(NearModConfig.get().searchNick);
        nickField.setChangedListener(v -> NearModConfig.get().searchNick = v);
        addDrawableChild(nickField);

        ButtonWidget saveBtn = ButtonWidget.builder(Text.literal("Сохранить и закрыть"), b -> {
            NearModConfig.save();
            close();
        }).dimensions(x, y + 40, W, 20).build();
        addDrawableChild(saveBtn);
    }

    @Override
    public void render(DrawContext context, int mouseX, int mouseY, float delta) {
        super.render(context, mouseX, mouseY, delta);
        int x = this.width / 2 - W / 2;
        int y = this.height / 2 - 40;
        context.drawText(this.textRenderer, "Поиск по нику (пусто = показывать всех):", x, y, 0xAAAAAA, true);
    }

    @Override
    public void close() {
        NearModConfig.save();
        if (this.client != null) this.client.setScreen(parent);
    }
}
