package com.lab.l7.routing;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.InputStreamReader;
import java.io.Reader;
import java.io.StringReader;
import java.nio.charset.StandardCharsets;
import java.util.List;
import com.lab.l7.upstream.Backend;
import com.lab.l7.upstream.Pool;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;

class RouterTest {

    static Router fromResource(String name) {
        Reader r = new InputStreamReader(RouterTest.class.getResourceAsStream(name), StandardCharsets.UTF_8);
        return Router.fromYaml(r);
    }

    static Router fromYaml(String yaml) {
        return Router.fromYaml(new StringReader(yaml));
    }

    // routes-test.yml: /api -> api, / -> static (listed in that order on purpose: order must not matter)
    final Router router = fromResource("/routes-test.yml");

    @ParameterizedTest
    @CsvSource({
            "/api,           api",
            "/api/users/42,  api",
            "/api/,          api",
            "/apiary,        static",     // a prefix only matches whole path segments
            "/,              static",
            "/index.html,    static",
    })
    void longestPrefixOnWholeSegmentsWins(String path, String pool) {
        assertThat(router.route(path).name()).isEqualTo(pool);
    }

    @Test
    void noMatchingRouteIsNull() {
        Router onlyApi = fromYaml("pools: {api: [a:1]}\nroutes: [{prefix: /api, pool: api}]");

        assertThat(onlyApi.route("/hello")).isNull();             // the handler answers 404
        assertThat(onlyApi.route("/apiary")).isNull();
    }

    @Test
    void prefixEndingInSlashMatchesWhatIsUnderIt() {
        Router r = fromYaml("pools: {s: [a:1]}\nroutes: [{prefix: /static/, pool: s}]");

        assertThat(r.route("/static/app.css")).isNotNull();
        assertThat(r.route("/static")).isNull();
    }

    @Test
    void eachPoolRoundRobinsOnItsOwn() {
        Pool api = router.route("/api");

        router.route("/").candidates();                           // traffic to another pool...
        router.route("/").candidates();

        assertThat(List.of(first(api), first(api), first(api)))  // ...doesn't shift this pool's turn
                .extracting(Backend::host).containsExactly("api-1", "api-2", "api-1");
    }

    static Backend first(Pool pool) {
        return pool.candidates().getFirst();
    }

    @Test
    void poolsNoRouteUsesAreReported() {
        assertThat(router.unusedPools()).extracting(Pool::name).containsExactly("unused");
    }

    @Test
    void theShippedRoutesYmlLoads() {
        Router shipped = fromResource("/routes.yml");

        assertThat(shipped.route("/users/42").name()).isEqualTo("users");
        assertThat(shipped.route("/orders").name()).isEqualTo("orders");
        assertThat(shipped.route("/hello").name()).isEqualTo("all");
        assertThat(shipped.unusedPools()).extracting(Pool::name).containsExactly("canary");
    }

    // --- mistakes are caught at startup ---

    // Each document is one line of YAML flow syntax: {pools: ..., routes: ...}
    @ParameterizedTest
    @CsvSource(delimiter = '|', value = {
            "{routes: []}                                                                  | pools: expected a mapping",
            "{pools: {a: [x:1]}}                                                           | routes: expected a list",
            "{pools: {a: []}, routes: []}                                                  | pool a has no backends",
            "{pools: {a: [localhost]}, routes: []}                                         | expected host:port",
            "{pools: {a: [localhost:http]}, routes: []}                                    | bad port",
            "{pools: {a: [localhost:70000]}, routes: []}                                   | port out of range",
            "{pools: {a: [x:1]}, routes: [{prefix: users, pool: a}]}                       | must start with /",
            "{pools: {a: [x:1]}, routes: [{prefix: /u, pool: b}]}                          | unknown pool b",
            "{pools: {a: [x:1]}, routes: [{prefix: /u, pool: a}, {prefix: /u, pool: a}]}   | appears twice",
    })
    void badConfigIsRejectedWithAClearMessage(String yaml, String message) {
        assertThatThrownBy(() -> fromYaml(yaml))
                .isInstanceOf(IllegalArgumentException.class)
                .hasMessageContaining(message);
    }

    @Test
    void yamlCannotBuildArbitraryJavaObjects() {
        // The classic SnakeYAML gadget (CVE-2022-1471). SnakeYAML 2.x already refuses global tags while
        // parsing; SafeConstructor is the second layer that would refuse it on 1.x, where the default
        // constructor instantiated it. Either way, no class may be loaded.
        assertThatThrownBy(() -> fromYaml("!!javax.script.ScriptEngineManager [!!java.net.URLClassLoader [[]]]"))
                .satisfies(e -> assertThat(e.getMessage())
                        .containsAnyOf("Global tag is not allowed", "could not determine a constructor"));
    }
}
