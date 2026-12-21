package dev.kaggle.rocky.data

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class JupyterClientTest {

    @Test
    fun `builds valid execute_request wire message and ws url`() {
        val req = JupyterMessageParser.buildExecuteRequest(
            code = "print(2 + 2)",
            clientSessionId = "sess-1",
            msgId = "msg-1",
        )
        val obj = Json.parseToJsonElement(req).jsonObject
        assertEquals("shell", obj["channel"]?.jsonPrimitive?.content)
        val header = obj["header"]!!.jsonObject
        assertEquals("execute_request", header["msg_type"]?.jsonPrimitive?.content)
        assertEquals("msg-1", header["msg_id"]?.jsonPrimitive?.content)
        assertEquals("sess-1", header["session"]?.jsonPrimitive?.content)
        assertEquals("print(2 + 2)", obj["content"]!!.jsonObject["code"]?.jsonPrimitive?.content)

        val wsUrl = JupyterMessageParser.buildChannelsWsUrl(
            "https://kkb-production.jupyter-proxy.kaggle.net/k/123/",
            "kern-abc",
            "sess-1",
        )
        assertEquals(
            "wss://kkb-production.jupyter-proxy.kaggle.net/k/123/api/kernels/kern-abc/channels?session_id=sess-1",
            wsUrl,
        )
    }

    @Test
    fun `parses status stream display_data error and execute_reply events`() {
        val statusEv = JupyterMessageParser.parseEvent(
            """{"header":{"msg_type":"status"},"parent_header":{"msg_id":"m1"},"content":{"execution_state":"busy"}}""",
        ) as JupyterExecutionEvent.Status
        assertEquals("busy", statusEv.executionState)
        assertEquals("m1", statusEv.parentMsgId)

        val streamEv = JupyterMessageParser.parseEvent(
            """{"header":{"msg_type":"stream"},"parent_header":{"msg_id":"m1"},"content":{"name":"stdout","text":"4\n"}}""",
        ) as JupyterExecutionEvent.Stream
        assertEquals("stdout", streamEv.name)
        assertEquals("4\n", streamEv.text)

        val displayEv = JupyterMessageParser.parseEvent(
            """{"header":{"msg_type":"execute_result"},"parent_header":{"msg_id":"m1"},"content":{"data":{"text/plain":"42","image/png":"abc=="}}}""",
        ) as JupyterExecutionEvent.DisplayData
        assertTrue(displayEv.isResult)
        assertEquals("42", displayEv.plainText)
        assertEquals("abc==", displayEv.imageBase64Png)

        val errEv = JupyterMessageParser.parseEvent(
            """{"header":{"msg_type":"error"},"parent_header":{"msg_id":"m1"},"content":{"ename":"ZeroDivisionError","evalue":"division by zero","traceback":["line 1"]}}""",
        ) as JupyterExecutionEvent.Error
        assertEquals("ZeroDivisionError", errEv.ename)
        assertEquals(listOf("line 1"), errEv.traceback)

        val replyEv = JupyterMessageParser.parseEvent(
            """{"header":{"msg_type":"execute_reply"},"parent_header":{"msg_id":"m1"},"content":{"status":"ok","execution_count":7}}""",
        ) as JupyterExecutionEvent.ExecuteReply
        assertEquals("ok", replyEv.status)
        assertEquals(7, replyEv.executionCount)
    }

    @Test
    fun `rejects static jupyterlab shell and bare root proxy urls`() {
        assertFalse(JupyterMessageParser.isLiveProxyUrl("https://kkb-production.jupyter-proxy.kaggle.net"))
        assertFalse(JupyterMessageParser.isLiveProxyUrl("https://kkb-production.jupyter-proxy.kaggle.net/"))
        assertFalse(
            JupyterMessageParser.isLiveProxyUrl(
                "https://kkb-production.jupyter-proxy.kaggle.net/static/assets/jupyterlab-v4/jupyterlab-index-45f63c0b2ef691ba.html?lsp=true&session=jwt",
            ),
        )
        assertFalse(
            JupyterMessageParser.isLiveProxyUrl(
                "https://kkb-production.jupyter-proxy.kaggle.net/api/events/subscribe",
            ),
        )
        assertTrue(
            JupyterMessageParser.isLiveProxyUrl(
                "https://kkb-production.jupyter-proxy.kaggle.net/k/123456/tok/proxy/",
            ),
        )
        assertTrue(
            JupyterMessageParser.isLiveProxyUrl(
                "https://kkb-production.jupyter-proxy.kaggle.net/k/123456/tok/proxy/api/kernels",
            ),
        )
    }
}
