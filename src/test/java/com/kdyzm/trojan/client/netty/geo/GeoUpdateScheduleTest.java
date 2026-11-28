package com.kdyzm.trojan.client.netty.geo;

import org.junit.Test;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertTrue;
import static org.junit.Assert.fail;

public class GeoUpdateScheduleTest {

    @Test
    public void testValidScheduleAccepted() {
        GeoUpdateSchedule schedule = new GeoUpdateSchedule(true, "  0   0 3 * * ? ");
        assertTrue(schedule.isEnabled());
        assertEquals("0 0 3 * * ?", schedule.getCron());
    }

    @Test
    public void testEmptyCronRejected() {
        assertRejected(null);
        assertRejected("");
        assertRejected("   ");
    }

    @Test
    public void testWrongFieldCountRejected() {
        assertRejected("0 0 3");
        assertRejected("0 0 3 * * ? * *");
    }

    @Test
    public void testMonthQuestionMarkRejected() {
        assertRejected("0 0 3 * ? ?");
    }

    @Test
    public void testPoisonExpressionsRejected() {
        //解析通过但计算下次时间抛 NoSuchElementException
        assertRejected("0 0 3 * L ?");
        //解析通过但永远没有下一次
        assertRejected("0 0 3 31 2 ?");
        assertRejected("0 0 3 * * ? 1970-1970");
    }

    @Test
    public void testYearOnlyScheduleAcceptedWhenFuture() {
        int nextYear = java.util.Calendar.getInstance().get(java.util.Calendar.YEAR) + 1;
        GeoUpdateSchedule schedule = new GeoUpdateSchedule(true, "0 0 3 * * ? " + nextYear);
        assertEquals("0 0 3 * * ? " + nextYear, schedule.getCron());
    }

    @Test
    public void testFromIntervalHoursMapping() {
        assertFalse(GeoUpdateSchedule.fromIntervalHours(0).isEnabled());
        assertEquals("0 0 0/6 * * ?", GeoUpdateSchedule.fromIntervalHours(6).getCron());
        assertEquals("0 0 0/23 * * ?", GeoUpdateSchedule.fromIntervalHours(23).getCron());
        assertEquals(GeoUpdateSchedule.DEFAULT_CRON, GeoUpdateSchedule.fromIntervalHours(24).getCron());
        assertEquals(GeoUpdateSchedule.DEFAULT_CRON, GeoUpdateSchedule.fromIntervalHours(47).getCron());
        assertEquals("0 0 3 1/2 * ?", GeoUpdateSchedule.fromIntervalHours(48).getCron());
        assertEquals("0 0 3 1/7 * ?", GeoUpdateSchedule.fromIntervalHours(168).getCron());
    }

    private void assertRejected(String cron) {
        try {
            new GeoUpdateSchedule(true, cron);
            fail("应拒绝 cron: " + cron);
        } catch (IllegalArgumentException expected) {
            // expected
        }
    }
}
