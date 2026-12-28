package idp.worker

import idp.outbound.application.OutboundEvents
import idp.outbound.application.OutboundSync
import idp.sharedkernel.observability.Failures
import idp.sharedkernel.outbox.EventHandler
import idp.sharedkernel.outbox.IdempotentHandler
import idp.sharedkernel.outbox.OutboxCleanupJob
import idp.sharedkernel.outbox.OutboxDispatcher
import idp.sharedkernel.outbox.ProcessedEventsCleanup
import idp.sharedkernel.scheduling.JobLocks
import idp.sharedkernel.scheduling.JobScheduler
import idp.sharedkernel.scheduling.ScheduledJob
import idp.sharedkernel.scheduling.TenantCleanup
import idp.sharedkernel.scheduling.TenantCleanupJob
import idp.sharedkernel.scheduling.TenantJobRunner
import idp.sharedkernel.tenant.PlatformTransaction
import idp.sharedkernel.tenant.TenantTransaction
import org.springframework.beans.factory.ObjectProvider
import org.springframework.beans.factory.annotation.Qualifier
import org.springframework.beans.factory.annotation.Value
import org.springframework.context.annotation.Bean
import org.springframework.context.annotation.Configuration
import org.springframework.context.event.ContextClosedEvent
import org.springframework.context.event.EventListener
import org.springframework.scheduling.annotation.EnableScheduling
import org.springframework.scheduling.annotation.Scheduled
import org.springframework.scheduling.annotation.SchedulingConfigurer
import org.springframework.scheduling.config.ScheduledTaskRegistrar
import org.springframework.stereotype.Component
import java.time.Duration

@Configuration(proxyBeanMethods = false)
@EnableScheduling
class ScheduleConfiguration {
    @Bean
    fun idempotentHandler(transaction: TenantTransaction) = IdempotentHandler(transaction)

    @Bean
    fun outboxDispatcher(
        platform: PlatformTransaction,
        idempotent: IdempotentHandler,
        handlers: ObjectProvider<EventHandler>,
        failures: Failures,
    ) = OutboxDispatcher(
        platform,
        idempotent,
        handlers.orderedStream().toList().filterNot { it.eventType in OutboundEvents.CALLING },
        failures = failures,
        except = OutboundEvents.CALLING,
    )

    /** For the events that call services of customers. One event a claim, so each thread that polls it works for one service. */
    @Bean
    fun callingDispatcher(
        platform: PlatformTransaction,
        idempotent: IdempotentHandler,
        handlers: ObjectProvider<EventHandler>,
        failures: Failures,
    ) = OutboxDispatcher(
        platform,
        idempotent,
        handlers.orderedStream().toList().filter { it.eventType in OutboundEvents.CALLING },
        batchSize = 1,
        failures = failures,
        only = OutboundEvents.CALLING,
    )

    @Bean
    fun processedEventsCleanup(
        @Qualifier("outboxDispatcher") dispatcher: OutboxDispatcher,
    ) = ProcessedEventsCleanup(dispatcher.redeliveryWindow)

    @Bean
    fun jobScheduler(
        platform: PlatformTransaction,
        transaction: TenantTransaction,
        cleanups: ObjectProvider<TenantCleanup>,
        others: ObjectProvider<ScheduledJob>,
        failures: Failures,
    ): JobScheduler {
        val tenants = TenantJobRunner(platform, transaction, failures)
        val jobs = listOf(OutboxCleanupJob(platform)) + cleanups.orderedStream().toList().map { TenantCleanupJob(it, tenants) }
        return JobScheduler(jobs + others.orderedStream().toList(), JobLocks(platform), failures)
    }
}

/** One batch per poll, so a stopping worker finishes its batch and leaves the rest to the others. */
@Component
class WorkerTimers(
    @Qualifier("outboxDispatcher") private val dispatcher: OutboxDispatcher,
    private val jobs: JobScheduler,
) {
    @Scheduled(fixedDelayString = "\${idp.outbox.poll-interval}")
    fun pollOutbox() {
        dispatcher.dispatch()
    }

    @Scheduled(fixedDelayString = "\${idp.jobs.tick-interval}")
    fun runDueJobs() {
        jobs.tick()
    }
}

/** Each of the threads polls on its own, so a service that does not answer holds one of them and no mail. */
@Component
class CallingTimers(
    @Qualifier("callingDispatcher") private val dispatcher: OutboxDispatcher,
    private val sync: OutboundSync,
    @Value("\${idp.outbound.threads}") private val threads: Int,
    @Value("\${idp.outbox.poll-interval}") private val interval: Duration,
) : SchedulingConfigurer {
    override fun configureTasks(registrar: ScheduledTaskRegistrar) {
        repeat(threads) { registrar.addFixedDelayTask({ dispatcher.dispatch() }, interval) }
    }

    @EventListener(ContextClosedEvent::class)
    fun stopSoon() = sync.stopSoon()
}
