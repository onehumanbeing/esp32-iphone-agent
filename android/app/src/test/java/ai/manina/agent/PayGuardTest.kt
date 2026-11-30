package ai.manina.agent

import ai.manina.agent.act.PayGuard
import ai.manina.agent.act.PayGuard.Kind
import ai.manina.agent.data.AskMode
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class PayGuardTest {
    @Test fun labels() {
        assertEquals(Kind.Money, PayGuard.kind("立即支付"))
        assertEquals(Kind.Money, PayGuard.kind("支付 ¥99.00"))
        assertEquals(Kind.Money, PayGuard.kind("立即支付 ¥41"))
        assertNull(PayGuard.kind("支付方式"))
        assertEquals(Kind.Irreversible, PayGuard.kind("删除"))
        assertEquals(Kind.Irreversible, PayGuard.kind("Delete account"))
        assertNull(PayGuard.kind("点开设置里的蓝牙页面然后看看有没有删除选项"))
        assertNull(PayGuard.kind("设置"))
    }

    @Test fun stepWords() {
        assertEquals("立即支付", PayGuard.guarded(PayGuard.labels("点'立即支付'"))?.second)
        assertEquals("提交订单", PayGuard.guarded(PayGuard.labels("点击 提交订单"))?.second)
        assertNull(PayGuard.guarded(PayGuard.labels("点击“支付方式”")))
    }

    @Test fun modesAndEarlierYes() {
        assertFalse(PayGuard.asks(Kind.Money, AskMode.Never, emptyList(), 3))
        assertTrue(PayGuard.asks(Kind.Irreversible, AskMode.Never, emptyList(), 3))
        assertFalse(PayGuard.asks(Kind.Money, AskMode.Payments, listOf(Kind.Money to 2), 5))
        assertTrue(PayGuard.asks(Kind.Money, AskMode.Payments, listOf(Kind.Money to 2), 2 + PayGuard.RECENT + 1))
        assertFalse(PayGuard.asks(Kind.Irreversible, AskMode.Payments, listOf(Kind.Irreversible to 1), 40))
    }
}
