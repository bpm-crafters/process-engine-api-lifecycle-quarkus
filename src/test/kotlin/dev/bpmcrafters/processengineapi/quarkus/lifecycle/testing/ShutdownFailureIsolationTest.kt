package dev.bpmcrafters.processengineapi.quarkus.lifecycle.testing

import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleParticipant
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import dev.bpmcrafters.processengineapi.quarkus.lifecycle.ProcessApplicationStoppedEvent
import io.quarkus.runtime.ShutdownEvent
import io.quarkus.test.QuarkusUnitTest
import jakarta.annotation.PreDestroy
import jakarta.enterprise.context.Dependent
import jakarta.enterprise.event.Observes
import jakarta.inject.Inject
import jakarta.inject.Singleton
import org.assertj.core.api.Assertions.assertThat
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.extension.RegisterExtension
import java.nio.file.Files
import java.nio.file.Path
import java.util.UUID

class ShutdownFailureIsolationTest {
  companion object {
    private val events = Path.of(System.getProperty("java.io.tmpdir"), "quarkus-pea-shutdown-${UUID.randomUUID()}.events")

    @JvmField
    @RegisterExtension
    val APPLICATION: QuarkusUnitTest = StandaloneLifecycleTestSupport.application(
      TestSubscriptions::class.java, TestSubscription::class.java, TestEvents::class.java,
      FailingStoppingParticipant::class.java, IndependentShutdownObserver::class.java
    )
      .overrideRuntimeConfigKey("test.lifecycle.events", events.toString())
      .setBeforeAllCustomizer { Files.createFile(events) }
      .setAfterUndeployListener {
        assertThat(Files.readAllLines(events)).containsExactly("stopping", "stopped", "dependent-destroyed", "shutdown-hook")
      }
      .setAfterAllCustomizer { Files.deleteIfExists(events) }
  }

  @field:Inject lateinit var lifecycle: ProcessApplicationLifecycle

  @Test
  fun `lifecycle cleanup failure does not skip an unrelated Quarkus shutdown observer`() {
    assertThat(lifecycle.getPhase()).isEqualTo(ProcessApplicationPhase.RUNNING)
    // Quarkus fires ShutdownEvent on undeploy; the extension checks the ordered callbacks afterward.
  }
}

@Dependent
class FailingStoppingParticipant @Inject constructor(private val events: TestEvents) : ProcessApplicationLifecycleParticipant {
  override fun getPhase() = ProcessApplicationPhase.STOPPING

  override fun onPhase(context: ProcessApplicationLifecycleContext) {
    events.record("stopping")
    error("intentional lifecycle shutdown failure")
  }

  @PreDestroy
  fun destroy() = events.record("dependent-destroyed")
}

@Singleton
class IndependentShutdownObserver @Inject constructor(private val events: TestEvents) {
  fun stopped(@Observes event: ProcessApplicationStoppedEvent) = events.record("stopped")

  fun shutdown(@Observes event: ShutdownEvent) = events.record("shutdown-hook")
}
