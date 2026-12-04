package io.asyncplus.fair;

import static org.junit.jupiter.api.Assertions.*;

import io.asyncplus.fair.agents.*;
import io.asyncplus.fair.bank.*;
import io.asyncplus.fair.binarytrees.*;
import io.asyncplus.fair.common.MockServer;
import io.asyncplus.fair.fanout.*;
import io.asyncplus.fair.rag.*;
import io.asyncplus.fair.uts.*;
import java.util.List;
import java.util.stream.Stream;
import org.junit.jupiter.api.AfterAll;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.TestInstance;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.MethodSource;

/** The shared correctness suite: every style must pass every check. */
@TestInstance(TestInstance.Lifecycle.PER_CLASS)
class FairTest {
    Backend backend;
    AgentWorld agents;
    RagWorld rag;

    @BeforeAll
    void start() throws Exception {
        backend = new Backend(1.0);
        agents = new AgentWorld(0.25, 1_000);
        rag = new RagWorld(new Index(8, 2_000, 64, 3L), 0.2);
    }

    @AfterAll
    void stop() {
        backend.close();
        agents.close();
        rag.close();
    }

    Stream<BinaryTrees> binaryTrees() {
        return Styles.binaryTrees().stream();
    }

    @ParameterizedTest
    @MethodSource("binaryTrees")
    void binaryTreesOutputMatchesSequential(BinaryTrees b) throws Exception {
        List<String> expected = new SequentialBinaryTrees().run(10);
        assertEquals("stretch tree of depth 11\t check: 4095", expected.get(0));
        assertEquals("1024\t trees of depth 4\t check: 31744", expected.get(1));
        assertEquals(expected, b.run(10));
        assertEquals(new SequentialBinaryTrees().run(16), b.run(16));
    }

    Stream<Uts> uts() {
        return Styles.uts().stream();
    }

    @ParameterizedTest
    @MethodSource("uts")
    void utsCountsEveryNode(Uts u) throws Exception {
        Uts.Params p = new Uts.Params(500, 8, 0.124875, 4, 5L);
        long expected = new SequentialUts().count(p);
        assertTrue(expected > 500);
        for (int i = 0; i < 5; i++) {
            assertEquals(expected, u.count(p));
        }
    }

    Stream<Bank> banks() {
        return Stream.concat(Styles.banks().stream(), Stream.of(
                new io.asyncplus.fair.bank.AsyncPlusAtomicBank(16),
                new io.asyncplus.fair.bank.AsyncPlusParForBank(0),
                new io.asyncplus.fair.bank.AsyncPlusParForBank(7)));
    }

    @ParameterizedTest
    @MethodSource("banks")
    void bankConservesMoney(Bank b) throws Exception {
        Bank.Workload w = new Bank.Workload(200, 100, 100_000, 150, 10, 3L);
        for (int i = 0; i < 3; i++) {
            Bank.Result r = b.run(w);
            assertEquals(200L * 100, r.total(), "money created or destroyed");
            assertEquals(w.transfers(), r.applied() + r.rejected());
            for (long bal : r.balances()) {
                assertTrue(bal >= 0, "negative balance");
            }
        }
    }

    Stream<Gateway> gateways() {
        return Styles.gateways().stream();
    }

    @ParameterizedTest
    @MethodSource("gateways")
    void gatewayBuildsPage(Gateway g) throws Exception {
        for (int i = 0; i < 50; i++) {
            Gateway.Page p = g.page(backend, 3, 10, 1_000, 5_000);
            assertEquals(new Gateway.Page("Product 10", 90.0, 3, 1, "great|ok", "1|2|3"), p);
        }
    }

    @ParameterizedTest
    @MethodSource("gateways")
    void gatewayOptionalPartsTimeOut(Gateway g) throws Exception {
        Gateway.Page p = g.page(backend, 3, 10, 1, 5_000);
        assertEquals("", p.reviews());
        assertEquals("", p.recs());
        assertEquals("Product 10", p.product());
        awaitIdle(backend.server(), g);
    }

    @ParameterizedTest
    @MethodSource("gateways")
    void gatewayDeadlineFailsFast(Gateway g) throws Exception {
        if (g instanceof SequentialGateway) {
            return; // checks the deadline only at the end, by design
        }
        long t0 = System.nanoTime();
        assertThrows(Exception.class, () -> g.page(backend, 3, 10, 1, 5));
        assertTrue((System.nanoTime() - t0) / 1e6 < 100);
    }

    Stream<Agent> agents() {
        return Styles.agents().stream();
    }

    @ParameterizedTest
    @MethodSource("agents")
    void agentAnswers(Agent a) throws Exception {
        for (int q = 0; q < 20; q++) {
            String r = a.answer(agents, q);
            assertTrue(r.startsWith("answer:" + q + "|"), r);
            int tools = q % 2 == 0 ? 4 : 3;
            assertEquals(tools, r.substring(r.indexOf('|') + 1).split(";").length, r);
        }
    }

    Stream<Rag> rags() {
        return Styles.rags().stream();
    }

    @ParameterizedTest
    @MethodSource("rags")
    void ragFindsTheSameDocuments(Rag r) throws Exception {
        for (int q = 0; q < 10; q++) {
            String expected = new SequentialRag().answer(rag, q);
            String docs = expected.substring(expected.indexOf(':') + 1);
            String got = r.answer(rag, q);
            assertTrue(got.equals("gen:" + docs) || got.equals("passages:" + docs), got + " vs " + expected);
        }
    }

    static void awaitIdle(MockServer s, Object who) throws InterruptedException {
        for (int i = 0; i < 300 && s.inFlight() > 0; i++) {
            Thread.sleep(2);
        }
        assertEquals(0, s.inFlight(), Styles.name(who) + " left calls running");
    }
}
