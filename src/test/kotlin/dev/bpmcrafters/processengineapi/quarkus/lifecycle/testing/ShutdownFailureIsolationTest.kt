package dev.bpmcrafters.processengineapi.quarkus.lifecycle.testing

import dev.bpmcrafters.processengineapi.Empty
import dev.bpmcrafters.processengineapi.MetaInfo
import dev.bpmcrafters.processengineapi.MetaInfoAware
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycle
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleContext
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationLifecycleParticipant
import dev.bpmcrafters.processengineapi.lifecycle.ProcessApplicationPhase
import dev.bpmcrafters.processengineapi.quarkus.lifecycle.ProcessApplicationStoppedEvent
import dev.bpmcrafters.processengineapi.quarkus.lifecycle.ProcessApplicationStoppingEvent
import dev.bpmcrafters.processengineapi.quarkus.lifecycle.TaskSubscriptionRegistrationEvent
import dev.bpmcrafters.processengineapi.task.SubscribeForTaskCmd
import dev.bpmcrafters.processengineapi.task.TaskSubscription
import dev.bpmcrafters.processengineapi.task.TaskSubscriptionApi
import dev.bpmcrafters.processengineapi.task.UnsubscribeFromTaskCmd
import io.quarkus.runtime.ShutdownEvent
import io.quarkus.test.QuarkusUnitTest
import jakarta.annotation.PreDestroy
import jakarta.annotation.Priority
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
import java.util.concurrent.CompletableFuture
import java.util.concurrent.CompletableFuture.completedFuture
import java.util.concurrent.CompletableFuture.failedFuture
import java.util.concurrent.CompletionException

private const val UNSUBSCRIBE_FAILURE = "intentional unsubscribe failure"

class ShutdownFailureIsolationTest {
  companion object {
    private val events = Path.of(System.getProperty("java.io.tmpdir"), "quarkus-pea-shutdown-${UUID.randomUUID()}.events")

    @JvmField
    @RegisterExtension
    val APPLICATION: QuarkusUnitTest = StandaloneLifecycleTestSupport.application(
      TestSubscription::class.java, TestEvents::class.java, ShutdownSubscriptions::class.java,
      TestSubscriptionRegistration::class.java, FailingSubscription::class.java, IndependentSubscription::class.java,
      DependentShutdownParticipant::class.java, IndependentShutdownObserver::class.java
    )
      .overrideRuntimeConfigKey("test.lifecycle.events", events.toString())
      .setBeforeAllCustomizer { Files.createFile(events) }
      .setAfterUndeployListener {
        assertThat(Files.readAllLines(events)).containsExactly(
          "registered-failing", "registered-independent",
          "unsubscribe-failing", "observed-unsubscribe-failure", "unsubscribe-independent", "released-independent",
          "stopping", "stopped", "dependent-destroyed", "shutdown-hook"
        )
      }
      .setAfterAllCustomizer { Files.deleteIfExists(events) }
  }

  @field:Inject lateinit var lifecycle: ProcessApplicationLifecycle
  @field:Inject lateinit var subscriptions: ShutdownSubscriptions

  @Test
  fun `failed unsubscribe does not skip independent subscription cleanup or shutdown callbacks`() {
    assertThat(lifecycle.getPhase()).isEqualTo(ProcessApplicationPhase.RUNNING)
    assertThat(subscriptions.activeCount()).isEqualTo(2)
    // Quarkus fires ShutdownEvent on undeploy; the extension checks the ordered callbacks afterward.
  }
}

@Dependent
class DependentShutdownParticipant @Inject constructor(private val events: TestEvents) : ProcessApplicationLifecycleParticipant {
  override fun getPhase() = ProcessApplicationPhase.STOPPING

  override fun onPhase(context: ProcessApplicationLifecycleContext) = Unit

  @PreDestroy
  fun destroy() = events.record("dependent-destroyed")
}

@Singleton
class IndependentShutdownObserver @Inject constructor(private val events: TestEvents) {
  fun stopping(@Observes event: ProcessApplicationStoppingEvent) = events.record("stopping")

  fun stopped(@Observes event: ProcessApplicationStoppedEvent) = events.record("stopped")

  fun shutdown(@Observes event: ShutdownEvent) = events.record("shutdown-hook")
}

@Singleton
class ShutdownSubscriptions @Inject constructor(private val events: TestEvents) : TaskSubscriptionApi {
  private val handles = mapOf("failing" to TestSubscription(), "independent" to TestSubscription())
  private val active = mutableSetOf<TaskSubscription>()

  fun activeCount() = active.size

  override fun getSupportedRestrictions() = emptySet<String>()
  override fun meta(instance: MetaInfoAware): MetaInfo = error("Not used in this test")

  override fun subscribeForTask(cmd: SubscribeForTaskCmd): CompletableFuture<TaskSubscription> {
    val key = checkNotNull(cmd.taskDescriptionKey)
    val handle = handles.getValue(key)
    check(active.add(handle))
    events.record("registered-$key")
    return completedFuture(handle)
  }

  override fun unsubscribe(cmd: UnsubscribeFromTaskCmd): CompletableFuture<Empty> {
    val key = handles.entries.single { it.value === cmd.subscription }.key
    events.record("unsubscribe-$key")
    check(cmd.subscription in active)
    if (key == "failing") return failedFuture(IllegalStateException(UNSUBSCRIBE_FAILURE))
    active.remove(cmd.subscription)
    events.record("released-$key")
    return completedFuture(Empty)
  }
}

@Singleton
@Priority(20)
class FailingSubscription @Inject constructor(private val events: TestEvents) : ProcessApplicationLifecycleParticipant {
  private val registration = TestSubscriptionRegistration("failing")

  fun register(@Observes @Priority(100) event: TaskSubscriptionRegistrationEvent) = registration.register(event)

  override fun getPhase() = ProcessApplicationPhase.STOPPING

  override fun onPhase(context: ProcessApplicationLifecycleContext) {
    try {
      registration.release()
    } catch (failure: CompletionException) {
      assertThat(failure).hasCauseInstanceOf(IllegalStateException::class.java).hasRootCauseMessage(UNSUBSCRIBE_FAILURE)
      events.record("observed-unsubscribe-failure")
      throw failure
    }
  }
}

@Singleton
@Priority(10)
class IndependentSubscription : ProcessApplicationLifecycleParticipant {
  private val registration = TestSubscriptionRegistration("independent")

  fun register(@Observes @Priority(200) event: TaskSubscriptionRegistrationEvent) = registration.register(event)

  override fun getPhase() = ProcessApplicationPhase.STOPPING

  override fun onPhase(context: ProcessApplicationLifecycleContext) = registration.release()
}
