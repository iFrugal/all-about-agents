package com.lazydevs.agents.server;

import static org.assertj.core.api.Assertions.assertThat;

import java.nio.file.Path;

import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;

import com.lazydevs.agents.server.service.EvalService;
import com.lazydevs.agents.api.store.ResultStore;
import com.lazydevs.agents.eval.model.ExperimentResult;
import com.lazydevs.agents.eval.run.Runner;
import com.lazydevs.agents.demo.DemoKit;

@SpringBootTest(properties = {
        "spring.datasource.url=jdbc:h2:mem:evalsvc;MODE=PostgreSQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
        "agents.home=${java.io.tmpdir}/agents-test"})
class EvalServiceTest {

    @org.springframework.test.context.DynamicPropertySource
    static void db(org.springframework.test.context.DynamicPropertyRegistry r) {
        TestDb.use(r, "evalsvc");
    }

    @Autowired EvalService eval;
    @Autowired ResultStore store;

    @TempDir Path dir;

    @Test
    void runsStoresAndReloadsAnExperiment() throws Exception {
        DemoKit.write(dir);
        var p = eval.prepare(dir.resolve("security.yaml"));
        ExperimentResult r = eval.run("default", p, Runner.Listener.NONE);
        ExperimentResult back = store.find("default", r.id()).orElseThrow();
        assertThat(back.summary()).isEqualTo(r.summary());
        assertThat(back.stamp()).isEqualTo(r.stamp());
        assertThat(back.results()).hasSameSizeAs(r.results());
        assertThat(back.results().get(0).scores().keySet()).containsExactly("injection", "end_state");
        assertThat(store.find("other-tenant", r.id())).isEmpty();
        store.setBaseline("default", "sec", r.id());
        assertThat(store.baseline("default", "sec")).contains(r.id());
        assertThat(eval.injectionScorers(p)).containsExactly("injection");
    }
}
