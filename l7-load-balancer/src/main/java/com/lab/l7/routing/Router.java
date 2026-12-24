package com.lab.l7.routing;

import java.io.Reader;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import com.lab.l7.upstream.Backend;
import com.lab.l7.upstream.Pool;
import org.yaml.snakeyaml.LoaderOptions;
import org.yaml.snakeyaml.Yaml;
import org.yaml.snakeyaml.constructor.SafeConstructor;

// Picks the pool for a request path: the longest route prefix that matches on whole path segments,
// so /users matches /users and /users/42 but not /usersettings. Like nginx's prefix `location` blocks,
// the order of routes in the file doesn't matter.
public final class Router {

    record Route(String prefix, Pool pool) {
        boolean matches(String path) {
            if (prefix.endsWith("/")) {
                return path.startsWith(prefix);                  // "/" and "/static/" end on a boundary already
            }
            return path.equals(prefix) || path.startsWith(prefix + "/");
        }
    }

    private final List<Route> routes;                            // longest prefix first
    private final List<Pool> unusedPools;

    Router(List<Route> routes, List<Pool> unusedPools) {
        this.routes = routes.stream()
                .sorted(Comparator.comparingInt((Route r) -> r.prefix().length()).reversed())
                .toList();
        this.unusedPools = List.copyOf(unusedPools);
    }

    // One catch-all route to these backends.
    public static Router single(List<Backend> backends) {
        return new Router(List.of(new Route("/", new Pool("default", backends))), List.of());
    }

    // null: no route matches, which the caller answers with 404
    public Pool route(String path) {
        for (Route r : routes) {
            if (r.matches(path)) {
                return r.pool();
            }
        }
        return null;
    }

    public List<Pool> unusedPools() {
        return unusedPools;
    }

    @Override
    public String toString() {
        StringBuilder sb = new StringBuilder();
        for (Route r : routes) {
            sb.append("  ").append(r.prefix()).append(" -> ").append(r.pool()).append('\n');
        }
        for (Pool p : unusedPools) {
            sb.append("  (no route) ").append(p).append('\n');
        }
        return sb.toString();
    }

    // Reads routes.yml. Every mistake is reported here, at startup, rather than on the first request.
    public static Router fromYaml(Reader yaml) {
        // SafeConstructor: the file can only produce maps, lists and scalars, never arbitrary Java objects
        Object root = new Yaml(new SafeConstructor(new LoaderOptions())).load(yaml);
        Map<?, ?> top = asMap(root, "the file");

        Map<String, Pool> pools = new LinkedHashMap<>();
        for (Map.Entry<?, ?> e : asMap(top.get("pools"), "pools").entrySet()) {
            String name = String.valueOf(e.getKey());
            List<?> entries = asList(e.getValue(), "pool " + name);
            if (entries.isEmpty()) {
                throw new IllegalArgumentException("pool " + name + " has no backends");
            }
            List<Backend> backends = new ArrayList<>();
            for (Object entry : entries) {
                if (!(entry instanceof String hostPort)) {
                    throw new IllegalArgumentException("pool " + name + ": expected host:port, got " + entry);
                }
                try {
                    backends.add(Backend.parse(hostPort.strip()));
                } catch (IllegalArgumentException ex) {
                    throw new IllegalArgumentException("pool " + name + ": " + ex.getMessage());
                }
            }
            pools.put(name, new Pool(name, backends));
        }

        List<Route> routes = new ArrayList<>();
        Set<String> prefixes = new HashSet<>();
        Set<Pool> used = new HashSet<>();
        for (Object item : asList(top.get("routes"), "routes")) {
            Map<?, ?> route = asMap(item, "a route");
            Object prefix = route.get("prefix");
            Object poolName = route.get("pool");
            if (!(prefix instanceof String p) || !p.startsWith("/")) {
                throw new IllegalArgumentException("route prefix must start with /, got " + prefix);
            }
            if (!prefixes.add(p)) {
                throw new IllegalArgumentException("route prefix " + p + " appears twice");
            }
            Pool pool = pools.get(String.valueOf(poolName));
            if (pool == null) {
                throw new IllegalArgumentException("route " + p + " uses unknown pool " + poolName
                        + " (pools: " + pools.keySet() + ")");
            }
            routes.add(new Route(p, pool));
            used.add(pool);
        }

        List<Pool> unused = pools.values().stream().filter(p -> !used.contains(p)).toList();
        return new Router(routes, unused);
    }

    private static Map<?, ?> asMap(Object o, String what) {
        if (!(o instanceof Map<?, ?> m)) {
            throw new IllegalArgumentException(what + ": expected a mapping, got " + o);
        }
        return m;
    }

    private static List<?> asList(Object o, String what) {
        if (!(o instanceof List<?> l)) {
            throw new IllegalArgumentException(what + ": expected a list, got " + o);
        }
        return l;
    }
}

