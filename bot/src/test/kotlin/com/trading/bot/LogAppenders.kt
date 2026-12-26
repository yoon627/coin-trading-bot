package com.trading.bot

import ch.qos.logback.classic.spi.ILoggingEvent
import ch.qos.logback.core.read.ListAppender
import java.util.concurrent.CopyOnWriteArrayList

/** 백그라운드 코루틴이 로그를 남기는 동안에도 읽을 수 있는 [ListAppender]. 기본 목록(ArrayList)은 그때 ConcurrentModificationException 을 낸다. */
internal fun concurrentLogAppender(): ListAppender<ILoggingEvent> = ListAppender<ILoggingEvent>().apply {
    list = CopyOnWriteArrayList()
    start()
}
