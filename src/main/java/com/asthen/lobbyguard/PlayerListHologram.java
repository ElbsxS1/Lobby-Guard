package com.asthen.lobbyguard;

import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Color;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.command.CommandSender;
import org.bukkit.configuration.file.FileConfiguration;
import org.bukkit.configuration.file.YamlConfiguration;
import org.bukkit.entity.Display;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.entity.TextDisplay;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerJoinEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.persistence.PersistentDataType;
import org.bukkit.scheduler.BukkitTask;
import org.bukkit.util.Transformation;
import org.joml.AxisAngle4f;
import org.joml.Vector3f;

/**
 * Lista de jogadores online no lobby, em colunas lado a lado (padrão: 4 colunas x 5 linhas = 20 nomes).
 *
 * <p>Cada coluna é um Text Display separado, então o alinhamento não depende de espaços nem de fonte.
 * Os displays não são persistentes: não ficam salvos no mundo e são recriados sozinhos quando o chunk carrega.
 */
final class PlayerListHologram implements Listener {

    private static final int MAX_COLUMNS = 8;
    private static final int MAX_ROWS = 20;
    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final LobbyGuard plugin;
    private final NamespacedKey tagKey;
    private final File file;
    private YamlConfiguration saved;
    private BukkitTask task;

    // Configuração (config.yml > playerlist)
    private boolean enabled;
    private boolean onlyLobby;
    private int columns;
    private int rows;
    private String title;
    private String nameFormat;
    private String overflowFormat;
    private float scale;
    private double columnSpacing;
    private double titleOffset;
    private double heightOffset;

    // Entidades e último texto enviado (para só atualizar quando mudar)
    private final TextDisplay[] columnDisplays = new TextDisplay[MAX_COLUMNS];
    private final String[] columnText = new String[MAX_COLUMNS];
    private TextDisplay header;
    private String headerText;

    PlayerListHologram(LobbyGuard plugin) {
        this.plugin = plugin;
        this.tagKey = new NamespacedKey(plugin, "playerlist_display");
        this.file = new File(plugin.getDataFolder(), "lista.yml");
    }

    // ------------------------------------------------------------------
    // Ciclo de vida
    // ------------------------------------------------------------------

    void start() {
        loadConfig();
        Bukkit.getPluginManager().registerEvents(this, plugin);
        sweep();
        task = Bukkit.getScheduler().runTaskTimer(plugin, this::refresh, 20L, 20L);
    }

    void stop() {
        if (task != null) {
            task.cancel();
            task = null;
        }
        despawnAll();
    }

    /** Chamado pelo /lobbyguard reload: relê a configuração e recria os displays. */
    void reload() {
        despawnAll();
        sweep();
        loadConfig();
        refresh();
    }

    private void loadConfig() {
        FileConfiguration c = plugin.getConfig();
        enabled = c.getBoolean("playerlist.enabled", true);
        onlyLobby = c.getBoolean("playerlist.only-lobby", false);
        columns = Math.max(1, Math.min(MAX_COLUMNS, c.getInt("playerlist.columns", 4)));
        rows = Math.max(1, Math.min(MAX_ROWS, c.getInt("playerlist.rows", 5)));
        title = c.getString("playerlist.title", "&6&lJogadores Online &7({count})");
        nameFormat = c.getString("playerlist.name-format", "&f{player}");
        overflowFormat = c.getString("playerlist.overflow-format", "&7e mais {count}...");
        scale = (float) Math.max(0.2, Math.min(8.0, c.getDouble("playerlist.scale", 1.0)));
        columnSpacing = Math.max(0.5, c.getDouble("playerlist.column-spacing", 3.0));
        titleOffset = c.getDouble("playerlist.title-offset", 1.4);
        heightOffset = c.getDouble("playerlist.height-offset", 1.0);
        saved = YamlConfiguration.loadConfiguration(file);
    }

    // ------------------------------------------------------------------
    // Posição (lista.yml)
    // ------------------------------------------------------------------

    private Location base() {
        if (!saved.contains("world")) {
            return null;
        }
        World w = Bukkit.getWorld(saved.getString("world", ""));
        if (w == null) {
            return null;
        }
        return new Location(w, saved.getDouble("x"), saved.getDouble("y") + heightOffset,
                saved.getDouble("z"), (float) saved.getDouble("yaw"), 0f);
    }

    private void savePosition(Location l) {
        saved.set("world", l.getWorld().getName());
        saved.set("x", l.getX());
        saved.set("y", l.getY());
        saved.set("z", l.getZ());
        saved.set("yaw", (double) l.getYaw());
        writeFile();
    }

    private void clearPosition() {
        saved = new YamlConfiguration();
        writeFile();
    }

    private void writeFile() {
        try {
            saved.save(file);
        } catch (IOException ex) {
            plugin.getLogger().severe("Falha ao salvar lista.yml: " + ex.getMessage());
        }
    }

    /** /lobbyguard setlista | removelista (a permissão lobbyguard.admin já é checada pelo plugin.yml). */
    boolean handleCommand(CommandSender sender, String sub) {
        if (sub.equals("removelista")) {
            clearPosition();
            despawnAll();
            sender.sendMessage(c("&aLista de jogadores removida."));
            return true;
        }
        if (!(sender instanceof Player p)) {
            sender.sendMessage(c("&cUse este comando dentro do jogo."));
            return true;
        }
        String lobby = plugin.getConfig().getString("worlds.lobby", "lobby");
        if (!p.getWorld().getName().equalsIgnoreCase(lobby)) {
            p.sendMessage(c("&cEntre no mundo do lobby (&e" + lobby + "&c) para usar este comando."));
            return true;
        }
        savePosition(p.getLocation());
        despawnAll();
        refresh();
        p.sendMessage(c("&aLista de jogadores posicionada aqui. As colunas se abrem para os lados, "
                + "lidas por quem está na frente de você (onde você está olhando)."));
        return true;
    }

    // ------------------------------------------------------------------
    // Eventos: atualiza logo que alguém entra ou sai
    // ------------------------------------------------------------------

    @EventHandler
    public void onJoin(PlayerJoinEvent e) {
        Bukkit.getScheduler().runTask(plugin, this::refresh);
    }

    @EventHandler
    public void onQuit(PlayerQuitEvent e) {
        // Durante o evento o jogador ainda está na lista; espera 1 tick.
        Bukkit.getScheduler().runTask(plugin, this::refresh);
    }

    // ------------------------------------------------------------------
    // Atualização
    // ------------------------------------------------------------------

    private void refresh() {
        if (!enabled) {
            despawnAll();
            return;
        }
        Location base = base();
        if (base == null) {
            despawnAll();
            return;
        }

        List<String> names = onlineNames();
        int total = names.size();
        int max = columns * rows;

        List<String> shown = new ArrayList<>();
        if (total <= max) {
            for (String n : names) {
                shown.add(nameFormat.replace("{player}", n));
            }
        } else {
            for (int i = 0; i < max - 1; i++) {
                shown.add(nameFormat.replace("{player}", names.get(i)));
            }
            shown.add(overflowFormat.replace("{count}", String.valueOf(total - (max - 1))));
        }

        int used = (shown.size() + rows - 1) / rows;

        // Título
        Location headerLoc = base.clone().add(0, titleOffset * scale, 0);
        if (header == null || !header.isValid()) {
            headerText = null; // display novo: precisa receber o texto de novo
        }
        header = ensure(header, headerLoc);
        if (header != null) {
            String text = title.replace("{count}", String.valueOf(total));
            if (!text.equals(headerText)) {
                headerText = text;
                header.text(LEGACY.deserialize(text));
            }
        }

        // Colunas
        for (int i = 0; i < MAX_COLUMNS; i++) {
            if (i >= used) {
                removeColumn(i);
                continue;
            }
            Location loc = columnLocation(base, i, used);
            if (columnDisplays[i] == null || !columnDisplays[i].isValid()) {
                columnText[i] = null; // display novo: precisa receber o texto de novo
            }
            columnDisplays[i] = ensure(columnDisplays[i], loc);
            TextDisplay td = columnDisplays[i];
            if (td == null) {
                continue;
            }
            if (td.getLocation().distanceSquared(loc) > 0.0001) {
                td.teleport(loc);
            }
            // Toda coluna tem sempre `rows` linhas, para o topo das colunas ficar alinhado.
            StringBuilder sb = new StringBuilder();
            for (int r = 0; r < rows; r++) {
                int idx = i * rows + r;
                if (r > 0) {
                    sb.append('\n');
                }
                sb.append(idx < shown.size() ? shown.get(idx) : " ");
            }
            String text = sb.toString();
            if (!text.equals(columnText[i])) {
                columnText[i] = text;
                td.text(LEGACY.deserialize(text));
            }
        }
    }

    /** Nomes online em ordem alfabética (sem & e § para ninguém conseguir injetar cor). */
    private List<String> onlineNames() {
        String lobby = plugin.getConfig().getString("worlds.lobby", "lobby");
        List<String> out = new ArrayList<>();
        for (Player p : Bukkit.getOnlinePlayers()) {
            if (onlyLobby && !p.getWorld().getName().equalsIgnoreCase(lobby)) {
                continue;
            }
            out.add(p.getName().replace("&", "").replace("§", ""));
        }
        out.sort(Comparator.comparing(s -> s.toLowerCase(Locale.ROOT)));
        return out;
    }

    /**
     * Posição da coluna i entre `used` colunas, centradas. Quem salvou a posição ficou de frente para onde os
     * jogadores vão ficar; esses jogadores olham no sentido contrário, então o "direita" deles é (cos, sin) do
     * yaw salvo. A coluna 0 fica à esquerda de quem lê.
     */
    private Location columnLocation(Location base, int i, int used) {
        double rad = Math.toRadians(base.getYaw());
        double rightX = Math.cos(rad);
        double rightZ = Math.sin(rad);
        double offset = (i - (used - 1) / 2.0) * columnSpacing * scale;
        return base.clone().add(rightX * offset, 0, rightZ * offset);
    }

    // ------------------------------------------------------------------
    // Entidades
    // ------------------------------------------------------------------

    private boolean chunkLoaded(Location loc) {
        World w = loc.getWorld();
        return w != null && w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4);
    }

    /** Devolve o display atual se ainda existir; senão cria um novo (só se o chunk estiver carregado). */
    private TextDisplay ensure(TextDisplay current, Location loc) {
        if (current != null && current.isValid()) {
            return current;
        }
        if (!chunkLoaded(loc)) {
            return null;
        }
        return loc.getWorld().spawn(loc, TextDisplay.class, td -> {
            td.setPersistent(false);
            td.setGravity(false);
            td.setInvulnerable(true);
            td.getPersistentDataContainer().set(tagKey, PersistentDataType.BYTE, (byte) 1);
            td.setBillboard(Display.Billboard.VERTICAL);
            td.setAlignment(TextDisplay.TextAlignment.LEFT);
            td.setShadowed(true);
            td.setSeeThrough(false);
            td.setDefaultBackground(false);
            td.setBackgroundColor(Color.fromARGB(110, 0, 0, 0));
            td.setBrightness(new Display.Brightness(15, 15));
            td.setTransformation(new Transformation(
                    new Vector3f(0f, 0f, 0f),
                    new AxisAngle4f(0f, 0f, 0f, 1f),
                    new Vector3f(scale, scale, scale),
                    new AxisAngle4f(0f, 0f, 0f, 1f)));
            td.text(Component.text(" "));
        });
    }

    private void removeColumn(int i) {
        if (columnDisplays[i] != null) {
            columnDisplays[i].remove();
            columnDisplays[i] = null;
        }
        columnText[i] = null;
    }

    private void despawnAll() {
        for (int i = 0; i < MAX_COLUMNS; i++) {
            removeColumn(i);
        }
        if (header != null) {
            header.remove();
            header = null;
        }
        headerText = null;
    }

    /** Apaga displays da lista que tenham sobrado (ex.: depois de um reload ou de um erro). */
    private void sweep() {
        for (World w : Bukkit.getWorlds()) {
            for (TextDisplay td : w.getEntitiesByClass(TextDisplay.class)) {
                if (isOurs(td)) {
                    td.remove();
                }
            }
        }
    }

    private boolean isOurs(Entity e) {
        return e.getPersistentDataContainer().has(tagKey, PersistentDataType.BYTE);
    }

    private static Component c(String text) {
        return LEGACY.deserialize(text);
    }
}
