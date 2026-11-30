package com.asthen.lobbyguard;

import java.util.ArrayList;
import java.util.Collection;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;

/** Contagem de kills por jogador e o ranking. Não depende do Bukkit, então dá para testar sozinha. */
final class KillTable {

    record Row(UUID id, String name, int kills) {
    }

    private final Map<UUID, Row> rows = new HashMap<>();

    /** Soma uma kill e guarda o nome atual do jogador. */
    void add(UUID id, String name) {
        Row old = rows.get(id);
        rows.put(id, new Row(id, name, (old == null ? 0 : old.kills()) + 1));
    }

    /** Define o total diretamente (usado ao carregar o arquivo). */
    void put(UUID id, String name, int kills) {
        rows.put(id, new Row(id, name, Math.max(0, kills)));
    }

    void clear() {
        rows.clear();
    }

    Collection<Row> all() {
        return rows.values();
    }

    /** Os {@code n} jogadores com mais kills: mais kills primeiro; empate resolvido pelo nome (sem diferenciar maiúsculas). */
    List<Row> top(int n) {
        List<Row> list = new ArrayList<>();
        for (Row r : rows.values()) {
            if (r.kills() > 0) {
                list.add(r);
            }
        }
        list.sort(Comparator.comparingInt((Row r) -> -r.kills())
                .thenComparing(r -> r.name().toLowerCase(Locale.ROOT))
                .thenComparing(Row::id));
        return new ArrayList<>(list.subList(0, Math.min(Math.max(0, n), list.size())));
    }
}
