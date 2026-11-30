package com.asthen.lobbyguard;

import java.util.ArrayList;
import java.util.List;

import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.serializer.legacy.LegacyComponentSerializer;
import org.bukkit.Bukkit;
import org.bukkit.Location;
import org.bukkit.NamespacedKey;
import org.bukkit.World;
import org.bukkit.entity.ArmorStand;
import org.bukkit.persistence.PersistentDataType;

/**
 * Holograma de várias linhas feito com um armor stand invisível por linha, cada um com o nome visível.
 *
 * <p>É a técnica clássica de holograma: funciona para Java e para Bedrock (o Geyser mostra o nome do armor
 * stand como nome flutuante). Os armor stands não são persistentes: não ficam salvos no mundo e são
 * recriados sozinhos quando o chunk carrega.
 */
final class Hologram {

    /** Uma linha: onde ela fica e o texto (com cores em &amp;). */
    record Line(Location loc, String text) {
    }

    private static final LegacyComponentSerializer LEGACY = LegacyComponentSerializer.legacyAmpersand();

    private final NamespacedKey tagKey;
    private final List<ArmorStand> stands = new ArrayList<>();
    private final List<String> texts = new ArrayList<>();

    Hologram(NamespacedKey tagKey) {
        this.tagKey = tagKey;
    }

    /** Faz o holograma mostrar exatamente estas linhas: cria, reposiciona, atualiza o texto e remove as que sobraram. */
    void render(List<Line> lines) {
        for (int i = stands.size() - 1; i >= lines.size(); i--) {
            ArmorStand old = stands.remove(i);
            texts.remove(i);
            if (old != null) {
                old.remove();
            }
        }
        while (stands.size() < lines.size()) {
            stands.add(null);
            texts.add(null);
        }

        for (int i = 0; i < lines.size(); i++) {
            Line line = lines.get(i);
            ArmorStand stand = stands.get(i);
            if (stand == null || !stand.isValid()) {
                stand = spawn(line.loc());
                stands.set(i, stand);
                texts.set(i, null); // armor stand novo: precisa receber o texto
                if (stand == null) {
                    continue; // chunk descarregado; tenta de novo no próximo ciclo
                }
            } else if (stand.getLocation().distanceSquared(line.loc()) > 0.0001) {
                stand.teleport(line.loc());
            }
            if (!line.text().equals(texts.get(i))) {
                texts.set(i, line.text());
                stand.customName(LEGACY.deserialize(line.text()));
            }
        }
    }

    /** Remove todas as linhas. */
    void clear() {
        for (ArmorStand stand : stands) {
            if (stand != null) {
                stand.remove();
            }
        }
        stands.clear();
        texts.clear();
    }

    /** Apaga armor stands deste holograma que tenham sobrado (ex.: depois de um reload ou de um erro). */
    static void sweep(NamespacedKey tagKey) {
        for (World w : Bukkit.getWorlds()) {
            for (ArmorStand stand : w.getEntitiesByClass(ArmorStand.class)) {
                if (stand.getPersistentDataContainer().has(tagKey, PersistentDataType.BYTE)) {
                    stand.remove();
                }
            }
        }
    }

    private ArmorStand spawn(Location loc) {
        World w = loc.getWorld();
        if (w == null || !w.isChunkLoaded(loc.getBlockX() >> 4, loc.getBlockZ() >> 4)) {
            return null;
        }
        return w.spawn(loc, ArmorStand.class, a -> {
            a.setVisible(false);
            a.setGravity(false);
            a.setMarker(true);
            a.setSmall(true);
            a.setBasePlate(false);
            a.setArms(false);
            a.setInvulnerable(true);
            a.setSilent(true);
            a.setCollidable(false);
            a.setCanPickupItems(false);
            a.setPersistent(false);
            a.setCustomNameVisible(true);
            a.customName(Component.text(" "));
            a.getPersistentDataContainer().set(tagKey, PersistentDataType.BYTE, (byte) 1);
        });
    }
}
