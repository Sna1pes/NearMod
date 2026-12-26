package com.example.nearmod;

import net.minecraft.client.gui.DrawContext;
import net.minecraft.client.gui.screen.Screen;
import net.minecraft.client.gui.widget.ButtonWidget;
import net.minecraft.client.gui.widget.TextFieldWidget;
import net.minecraft.text.Text;

public class NearModConfigScreen extends Screen {
private static final int W = 240;
private static final int STEP = 10;
private final Screen parent;
private TextFieldWidget nickField;
private ButtonWidget moveTargetBtn;
private boolean movePanel = true; // что двигают стрелки: true — панель, false — красный блок

public NearModConfigScreen() { this(null); }

public NearModConfigScreen(Screen parent) {
    super(Text.literal("NearMod — настройки"));
    this.parent = parent;
}

private void move(int dx, int dy) {
    NearModConfig cfg = NearModConfig.get();
    if (movePanel) {
        cfg.panelX = Math.max(0, cfg.panelX + dx);
        cfg.panelY = Math.max(0, cfg.panelY + dy);
    } else {
        cfg.hitX = Math.max(0, cfg.hitX + dx);
        cfg.hitY = Math.max(0, cfg.hitY + dy);
    }
    NearModConfig.save();
}

@Override
protected void init() {
    int x = this.width / 2 - W / 2;
    int y = this.height / 2 - 110;

    nickField = new TextFieldWidget(this.textRenderer, x, y + 12, W, 20, Text.literal("Ник"));
    nickField.setMaxLength(32);
    nickField.setText(NearModConfig.get().searchNick);
    nickField.setChangedListener(v -> NearModConfig.get().searchNick = v);
    addDrawableChild(nickField);

    addDrawableChild(ButtonWidget.builder(Text.literal("Сохранить и закрыть"), b -> {
        NearModConfig.save();
        close();
    }).dimensions(x, y + 40, W, 20).build());

    // Размер панели
    addDrawableChild(ButtonWidget.builder(Text.literal("− меньше"), b -> {
        NearModConfig cfg = NearModConfig.get();
        cfg.panelScale = Math.max(0.5f, Math.round((cfg.panelScale - 0.25f) * 100f) / 100f);
        NearModConfig.save();
    }).dimensions(x, y + 70, W / 2 - 3, 20).build());

    addDrawableChild(ButtonWidget.builder(Text.literal("+ больше"), b -> {
        NearModConfig cfg = NearModConfig.get();
        cfg.panelScale = Math.min(2.0f, Math.round((cfg.panelScale + 0.25f) * 100f) / 100f);
        NearModConfig.save();
    }).dimensions(x + W / 2 + 3, y + 70, W / 2 - 3, 20).build());

    // Переключатель: что двигают стрелки
    moveTargetBtn = ButtonWidget.builder(Text.literal("Двигаю: Панель"), b -> {
        movePanel = !movePanel;
        moveTargetBtn.setMessage(Text.literal(movePanel ? "Двигаю: Панель" : "Двигаю: Блок ударенных"));
    }).dimensions(x, y + 98, W, 20).build();
    addDrawableChild(moveTargetBtn);

    // Стрелки перемещения выбранного модуля
    int bw = (W - 12) / 4;
    addDrawableChild(ButtonWidget.builder(Text.literal("←"), b -> move(-STEP, 0)).dimensions(x, y + 122, bw, 20).build());
    addDrawableChild(ButtonWidget.builder(Text.literal("↑"), b -> move(0, -STEP)).dimensions(x + (bw + 4), y + 122, bw, 20).build());
    addDrawableChild(ButtonWidget.builder(Text.literal("↓"), b -> move(0, STEP)).dimensions(x + (bw + 4) * 2, y + 122, bw, 20).build());
    addDrawableChild(ButtonWidget.builder(Text.literal("→"), b -> move(STEP, 0)).dimensions(x + (bw + 4) * 3, y + 122, bw, 20).build());

    // Сброс позиций по отдельности
    addDrawableChild(ButtonWidget.builder(Text.literal("Панель в угол"), b -> {
        NearModConfig cfg = NearModConfig.get();
        cfg.panelX = 5;
        cfg.panelY = 5;
        NearModConfig.save();
    }).dimensions(x, y + 150, W / 2 - 3, 20).build());

    addDrawableChild(ButtonWidget.builder(Text.literal("Блок в угол"), b -> {
        NearModConfig cfg = NearModConfig.get();
        cfg.hitX = 5;
        cfg.hitY = 5;
        NearModConfig.save();
    }).dimensions(x + W / 2 + 3, y + 150, W / 2 - 3, 20).build());
}

@Override
public void render(DrawContext context, int mouseX, int mouseY, float delta) {
    super.render(context, mouseX, mouseY, delta);
    int x = this.width / 2 - W / 2;
    int y = this.height / 2 - 110;
    NearModConfig cfg = NearModConfig.get();
    context.drawText(this.textRenderer, "Поиск по нику (пусто = показывать всех):", x, y, 0xFFAAAAAA, true);
    context.drawText(this.textRenderer, "Размер панели: " + cfg.panelScale + "×", x, y + 62, 0xFFAAAAAA, true);
    context.drawText(this.textRenderer,
            "Панель: " + cfg.panelX + "," + cfg.panelY + " | Блок: " + cfg.hitX + "," + cfg.hitY,
            x, y + 180, 0xFFAAAAAA, true);
    context.drawText(this.textRenderer, "H — скрыть/показать всё. Красный — ближе 20 м.", x, y + 192, 0xFFAAAAAA, true);
}

@Override
public void close() {
    NearModConfig.save();
    if (this.client != null) this.client.setScreen(parent);
}
}
