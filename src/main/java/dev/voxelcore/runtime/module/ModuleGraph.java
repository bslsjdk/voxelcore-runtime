package dev.voxelcore.runtime.module;

import dev.voxelcore.api.module.ModuleDescriptor;

import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.Collection;
import java.util.Deque;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.NavigableMap;
import java.util.Objects;
import java.util.TreeMap;

/**
 * Deterministic dependency-first ordering for module descriptors.
 *
 * <p>Complexity is O(V + E) after descriptor indexing, with deterministic
 * identifier ordering for otherwise independent modules.</p>
 */
public final class ModuleGraph {
    private ModuleGraph() {
    }

    public static List<ModuleDescriptor> resolve(Collection<ModuleDescriptor> descriptors) {
        Objects.requireNonNull(descriptors, "descriptors");

        NavigableMap<String, ModuleDescriptor> modules = new TreeMap<>();
        for (ModuleDescriptor descriptor : descriptors) {
            Objects.requireNonNull(descriptor, "descriptor");
            if (modules.putIfAbsent(descriptor.id(), descriptor) != null) {
                throw new IllegalArgumentException("duplicate module id: " + descriptor.id());
            }
        }

        for (ModuleDescriptor descriptor : modules.values()) {
            for (String dependency : descriptor.dependencies()) {
                if (!modules.containsKey(dependency)) {
                    throw new IllegalArgumentException(
                            "module '" + descriptor.id()
                                    + "' requires missing module '" + dependency + "'");
                }
            }
        }

        Map<String, VisitState> states = new HashMap<>();
        Deque<String> path = new ArrayDeque<>();
        List<ModuleDescriptor> ordered = new ArrayList<>(modules.size());

        for (String id : modules.navigableKeySet()) {
            visit(id, modules, states, path, ordered);
        }
        return List.copyOf(ordered);
    }

    private static void visit(
            String id,
            NavigableMap<String, ModuleDescriptor> modules,
            Map<String, VisitState> states,
            Deque<String> path,
            List<ModuleDescriptor> ordered) {
        VisitState state = states.get(id);
        if (state == VisitState.VISITED) {
            return;
        }
        if (state == VisitState.VISITING) {
            List<String> cycle = new ArrayList<>(path);
            int start = cycle.indexOf(id);
            if (start >= 0) {
                cycle = new ArrayList<>(cycle.subList(start, cycle.size()));
            }
            cycle.add(id);
            throw new IllegalArgumentException(
                    "module dependency cycle: " + String.join(" -> ", cycle));
        }

        states.put(id, VisitState.VISITING);
        path.addLast(id);
        for (String dependency : modules.get(id).dependencies()) {
            visit(dependency, modules, states, path, ordered);
        }
        path.removeLast();
        states.put(id, VisitState.VISITED);
        ordered.add(modules.get(id));
    }

    private enum VisitState {
        VISITING,
        VISITED
    }
}
