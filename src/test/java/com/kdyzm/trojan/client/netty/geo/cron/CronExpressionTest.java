package com.kdyzm.trojan.client.netty.geo.cron;

import org.junit.Test;

import java.text.ParseException;
import java.util.Calendar;
import java.util.Date;

import static org.junit.Assert.assertEquals;
import static org.junit.Assert.assertFalse;
import static org.junit.Assert.assertNotNull;
import static org.junit.Assert.assertTrue;

public class CronExpressionTest {

    @Test
    public void testValidExpressions() {
        assertTrue(CronExpression.isValidExpression("0 0 3 * * ?"));
        assertTrue(CronExpression.isValidExpression("0 10 18 * * ?"));
        assertTrue(CronExpression.isValidExpression("0 0/30 * * * ?"));
        assertTrue(CronExpression.isValidExpression("0 0 3 ? * MON"));
        assertTrue(CronExpression.isValidExpression("0 0 3 * * ? 2027"));
    }

    @Test
    public void testQuartzSpecialCharactersAccepted() {
        //日/周特殊字符 L、W、#：Spring 自带实现不支持，这里确认自带的 Quartz 版本支持
        assertTrue(CronExpression.isValidExpression("0 0 3 L * ?"));
        assertTrue(CronExpression.isValidExpression("0 0 3 15W * ?"));
        assertTrue(CronExpression.isValidExpression("0 0 3 ? * 5L"));
        assertTrue(CronExpression.isValidExpression("0 0 3 ? * 5#2"));
    }

    @Test
    public void testInvalidExpressions() {
        assertFalse(CronExpression.isValidExpression("bad"));
        assertFalse(CronExpression.isValidExpression("0 0 3"));
        assertFalse(CronExpression.isValidExpression("61 0 3 * * ?"));
        assertFalse(CronExpression.isValidExpression("0 0 3 32 * ?"));
    }

    @Test
    public void testNextTimeIsAfterGivenAndMatchesFields() throws Exception {
        CronExpression expression = new CronExpression("0 0 3 * * ?");
        Calendar from = Calendar.getInstance();
        from.set(2026, Calendar.JANUARY, 1, 12, 0, 0);
        from.set(Calendar.MILLISECOND, 0);

        Date next = expression.getNextValidTimeAfter(from.getTime());
        assertNotNull(next);
        Calendar result = Calendar.getInstance();
        result.setTime(next);
        assertEquals(2026, result.get(Calendar.YEAR));
        assertEquals(Calendar.JANUARY, result.get(Calendar.MONTH));
        assertEquals(2, result.get(Calendar.DAY_OF_MONTH));
        assertEquals(3, result.get(Calendar.HOUR_OF_DAY));
        assertEquals(0, result.get(Calendar.MINUTE));
        assertEquals(0, result.get(Calendar.SECOND));
    }

    @Test
    public void testYearFieldLimitsFutureRuns() throws Exception {
        Calendar from = Calendar.getInstance();
        from.set(2026, Calendar.JUNE, 1, 0, 0, 0);
        CronExpression expression = new CronExpression("0 0 3 * * ? 2027");
        Date next = expression.getNextValidTimeAfter(from.getTime());
        assertNotNull(next);
        Calendar result = Calendar.getInstance();
        result.setTime(next);
        assertEquals(2027, result.get(Calendar.YEAR));
        assertEquals(3, result.get(Calendar.HOUR_OF_DAY));
    }

    @Test(expected = ParseException.class)
    public void testConstructorRejectsInvalid() throws Exception {
        new CronExpression("0 0 3");
    }

    @Test
    public void testEveryThirtyMinutesAdvancesCorrectly() throws Exception {
        Calendar from = Calendar.getInstance();
        from.set(2026, Calendar.MARCH, 1, 10, 10, 0);
        CronExpression expression = new CronExpression("0 0/30 * * * ?");
        Date first = expression.getNextValidTimeAfter(from.getTime());
        Date second = expression.getNextValidTimeAfter(first);
        Calendar c = Calendar.getInstance();
        c.setTime(first);
        assertEquals(10, c.get(Calendar.HOUR_OF_DAY));
        assertEquals(30, c.get(Calendar.MINUTE));
        assertEquals(60 * 30 * 1000L, second.getTime() - first.getTime());
    }
}
