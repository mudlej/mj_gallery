package com.mudlej.mjgallery.diagnostics

import android.content.Context
import com.mudlej.mjgallery.domain.media.MediaKeyCodec
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope

fun createDiagnosticCapability(
    context: Context,
    processScope: CoroutineScope,
    ioDispatcher: CoroutineDispatcher,
    applicationFacts: DiagnosticApplicationFacts,
    idGenerator: DiagnosticIdGenerator,
): DiagnosticCapability {
    val random = SecureDiagnosticRandom()
    return LocalDiagnosticRecorder(
        context = context.applicationContext,
        processScope = processScope,
        ioDispatcher = ioDispatcher,
        clock = AndroidDiagnosticClock,
        keyMaterialSource = random,
        random = random,
        idGenerator = idGenerator,
        processExitSource = AndroidProcessExitSource(context.applicationContext, idGenerator, ioDispatcher),
        mediaKeyCodec = MediaKeyCodec(),
        mirror = BuildVariantDiagnosticMirror(
            mirrorToLogcat = applicationFacts.mirrorToLogcat,
            collectBenchmarkCounts = applicationFacts.collectBenchmarkCounts,
        ),
        applicationFacts = applicationFacts,
    )
}

fun createDiagnosticShareValidator(
    context: Context,
    ioDispatcher: CoroutineDispatcher,
    idGenerator: DiagnosticIdGenerator,
    diagnosticSink: DiagnosticSink? = null,
): DiagnosticShareValidator = LocalDiagnosticShareValidator(
    context = context.applicationContext,
    ioDispatcher = ioDispatcher,
    idGenerator = idGenerator,
    diagnosticSink = diagnosticSink,
)

fun createDiagnosticIdGenerator(): DiagnosticIdGenerator =
    RandomDiagnosticIdGenerator(SecureDiagnosticRandom())

fun createProcessSummaryController(
    context: Context,
    ioDispatcher: CoroutineDispatcher,
    idGenerator: DiagnosticIdGenerator,
): ProcessSummaryController = LocalProcessSummaryController(
    stateMachine = ProcessSummaryStateMachine(
        ProcessSummaryEncoder(),
        AndroidProcessSummaryPlatform(context.applicationContext, idGenerator),
    ),
    clock = AndroidDiagnosticClock,
    dispatcher = ioDispatcher,
)
