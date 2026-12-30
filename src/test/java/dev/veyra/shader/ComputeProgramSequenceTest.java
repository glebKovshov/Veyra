package dev.veyra.shader;

import org.junit.jupiter.api.Test;

import java.util.List;

import static org.junit.jupiter.api.Assertions.assertEquals;

class ComputeProgramSequenceTest {
    @Test
    void beginComputeComponentsRunBeforeTheirMatchingGraphicsPrograms() {
        assertEquals(ShaderPassPhase.BEGIN, ShaderPassPhase.forProgram("begin"));
        assertEquals(ShaderPassPhase.BEGIN, ShaderPassPhase.forProgram("begin99"));

        var events = ComputeProgramSequence.interleave(ShaderPassPhase.BEGIN,
                List.of("begin1", "begin"), List.of("begin", "begin1"));

        assertEquals(List.of(
                ComputeProgramSequence.Event.compute("begin"),
                ComputeProgramSequence.Event.graphics("begin", 0),
                ComputeProgramSequence.Event.compute("begin1"),
                ComputeProgramSequence.Event.graphics("begin1", 1)), events);
    }

    @Test
    void computeComponentsRunAtTheirParentPostProgramBoundary() {
        var events = ComputeProgramSequence.interleave(ShaderPassPhase.COMPOSITE,
                List.of("composite1", "composite", "final"),
                List.of("composite", "composite1", "final"));

        assertEquals(List.of(
                ComputeProgramSequence.Event.compute("composite"),
                ComputeProgramSequence.Event.graphics("composite", 0),
                ComputeProgramSequence.Event.compute("composite1"),
                ComputeProgramSequence.Event.graphics("composite1", 1),
                ComputeProgramSequence.Event.compute("final"),
                ComputeProgramSequence.Event.graphics("final", 2)), events);
    }

    @Test
    void computeOnlyPassesStayInNumericPassOrder() {
        var events = ComputeProgramSequence.interleave(ShaderPassPhase.DEFERRED,
                List.of("deferred10", "deferred", "deferred2"),
                List.of("deferred", "deferred2", "deferred10"));

        assertEquals(List.of(
                ComputeProgramSequence.Event.compute("deferred"),
                ComputeProgramSequence.Event.graphics("deferred", 0),
                ComputeProgramSequence.Event.compute("deferred2"),
                ComputeProgramSequence.Event.graphics("deferred2", 1),
                ComputeProgramSequence.Event.compute("deferred10"),
                ComputeProgramSequence.Event.graphics("deferred10", 2)), events);
    }

    @Test
    void computeProgramWithoutFragmentPassRunsBeforeTheNextPostProgram() {
        var events = ComputeProgramSequence.interleave(ShaderPassPhase.PREPARE,
                List.of("prepare2"), List.of("prepare", "prepare3"));

        assertEquals(List.of(
                ComputeProgramSequence.Event.graphics("prepare", 0),
                ComputeProgramSequence.Event.compute("prepare2"),
                ComputeProgramSequence.Event.graphics("prepare3", 1)), events);
    }

    @Test
    void eachPostPhaseKeepsComputeOnlyPassesInPhaseOrder() {
        assertEquals(List.of(ComputeProgramSequence.Event.compute("prepare")),
                ComputeProgramSequence.interleave(ShaderPassPhase.PREPARE, List.of("prepare"), List.of()));
        assertEquals(List.of(ComputeProgramSequence.Event.compute("deferred")),
                ComputeProgramSequence.interleave(ShaderPassPhase.DEFERRED, List.of("deferred"), List.of()));
        assertEquals(List.of(ComputeProgramSequence.Event.compute("final")),
                ComputeProgramSequence.interleave(ShaderPassPhase.COMPOSITE, List.of("final"), List.of()));
    }
    @Test
    void framePlanScheduleReusesEventsAndInvalidatesOnComputeChanges() {
        var schedule = new ComputeProgramSequence.Schedule(List.of("composite", "composite", "final"));
        var computes = new java.util.ArrayList<>(List.of("composite", "final"));
        var events = schedule.events(ShaderPassPhase.COMPOSITE, computes);
        org.junit.jupiter.api.Assertions.assertSame(events,
                schedule.events(ShaderPassPhase.COMPOSITE, List.copyOf(computes)));
        computes.remove("final");
        var changed = schedule.events(ShaderPassPhase.COMPOSITE, computes);
        org.junit.jupiter.api.Assertions.assertNotSame(events, changed);
        assertEquals(ComputeProgramSequence.interleave(ShaderPassPhase.COMPOSITE, computes,
                List.of("composite", "composite", "final")), changed);
        assertEquals(2, changed.getLast().graphicsIndex());
    }
}
