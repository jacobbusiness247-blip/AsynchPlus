package io.asyncplus.game;

import com.artemis.Aspect;
import com.artemis.Component;
import com.artemis.ComponentMapper;
import com.artemis.WorldConfigurationBuilder;
import com.artemis.BaseEntitySystem;
import com.artemis.utils.IntBag;
import io.asyncplus.Par;

/**
 * The Artemis-odb entity component system, a real Java ECS used by libGDX games. Every agent is
 * an entity with an {@link AgentRef} component; the four systems are ordinary
 * {@code IteratingSystem}s and {@code world.process()} runs them in order.
 *
 * <p>Two variants share all of this code. {@code artemis} runs the systems the way Artemis-odb
 * ships, one entity after another on the game thread. {@code artemis-asyncplus} changes only the
 * scheduler: each system's entity loop goes through the AsyncPlus {@code Par} runtime.</p>
 */
public final class ArtemisEngine implements Engine {
    /** Links an entity to its row in the game's data arrays. */
    public static final class AgentRef extends Component {
        public int index;
    }

    /**
     * One game system as an Artemis system. It is Artemis-odb's {@code IteratingSystem}, written
     * out on {@code BaseEntitySystem} because {@code IteratingSystem.processSystem()} is final
     * and the AsyncPlus variant replaces exactly that loop.
     */
    abstract static class AgentSystem extends BaseEntitySystem {
        ComponentMapper<AgentRef> refs;
        final World game;

        AgentSystem(World game) {
            super(Aspect.all(AgentRef.class));
            this.game = game;
        }

        abstract void update(World w, int agent);

        /** The loop of {@code IteratingSystem.processSystem()}. */
        @Override
        protected void processSystem() {
            IntBag active = subscription.getEntities();
            int[] ids = active.getData();
            for (int k = 0, s = active.size(); k < s; k++) {
                process(ids[k]);
            }
        }

        protected void process(int entityId) {
            update(game, refs.get(entityId).index);
        }
    }

    /**
     * The scheduler swap: the same system, but its entity loop is a self-splitting AsyncPlus loop
     * instead of a plain one. Nothing else in the game or the ECS changes.
     */
    abstract static class ParAgentSystem extends AgentSystem {
        ParAgentSystem(World game) {
            super(game);
        }

        @Override
        protected void processSystem() {
            IntBag active = subscription.getEntities();
            int[] ids = active.getData();
            int size = active.size();
            Par.run(() -> Par.sumLong(0, size, k -> {
                process(ids[k]);
                return 0L;
            }));
        }
    }

    private final com.artemis.World ecs;
    private final boolean parallel;

    public ArtemisEngine(World game, boolean parallel, int workers) {
        this.parallel = parallel;
        if (parallel) {
            Par.setParallelism(workers);
        }
        AgentSystem[] systems = parallel
                ? new AgentSystem[] {
                    new ParAgentSystem(game) { void update(World w, int i) { Systems.think(w, i); } },
                    new ParAgentSystem(game) { void update(World w, int i) { Systems.plan(w, i); } },
                    new ParAgentSystem(game) { void update(World w, int i) { Systems.move(w, i); } },
                    new ParAgentSystem(game) { void update(World w, int i) { Systems.animate(w, i); } } }
                : new AgentSystem[] {
                    new AgentSystem(game) { void update(World w, int i) { Systems.think(w, i); } },
                    new AgentSystem(game) { void update(World w, int i) { Systems.plan(w, i); } },
                    new AgentSystem(game) { void update(World w, int i) { Systems.move(w, i); } },
                    new AgentSystem(game) { void update(World w, int i) { Systems.animate(w, i); } } };
        ecs = new com.artemis.World(new WorldConfigurationBuilder().with(systems).build());
        ComponentMapper<AgentRef> refs = ecs.getMapper(AgentRef.class);
        for (int i = 0; i < game.n; i++) {
            int e = ecs.create();
            refs.create(e).index = i;
        }
        // one tick with the systems switched off registers the new entities with them
        for (AgentSystem s : systems) {
            s.setEnabled(false);
        }
        ecs.process();
        for (AgentSystem s : systems) {
            s.setEnabled(true);
        }
    }

    @Override
    public String name() {
        return parallel ? "artemis-asyncplus" : "artemis";
    }

    @Override
    public void runSystems(World w) {
        ecs.setDelta(Systems.DT);
        ecs.process();
    }

    @Override
    public void close() {
        if (parallel) {
            Par.scheduler().shutdown();
        }
        ecs.dispose();
    }
}
