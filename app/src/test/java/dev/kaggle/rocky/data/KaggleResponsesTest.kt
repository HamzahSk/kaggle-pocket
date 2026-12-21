package dev.kaggle.rocky.data

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class KaggleResponsesTest {

    @Test
    fun `parses bare array list response as returned by legacy gateway`() {
        val body = """
            [
              {"id":0,"ref":"goodpjw2008/sample-notebook","title":"Sample","author":"goodpjw2008",
               "slug":"sample-notebook","lastRunTime":"2026-12-01T10:20:30.000Z","language":"python",
               "kernelType":"notebook","totalVotes":12,"currentVersionNumber":3,"enableGpu":true,
               "machineShape":"NvidiaTeslaT4","dockerImage":"gcr.io/kaggle-images/python"},
              {"id":42,"ref":"azahdev/opencode","title":"opencode","author":"azahdev",
               "language":"Python","kernelType":"notebook","totalVotes":1}
            ]
        """.trimIndent()

        val parsed = KaggleResponses.parseKernelList(body)
        assertEquals(2, parsed.kernels.size)
        val first = parsed.kernels[0]
        assertEquals("goodpjw2008/sample-notebook", first.ref)
        assertEquals("goodpjw2008", first.owner)
        assertEquals("sample-notebook", first.kernelSlug)
        assertEquals("Sample", first.title)
        assertEquals(12, first.totalVotes)
        assertEquals(3, first.currentVersionNumber)
        assertTrue(first.enableGpu)
        assertEquals("NvidiaTeslaT4", first.machineShape)
        assertEquals("2026-12-01T10:20:30.000Z", first.lastRunTime)
        assertEquals("azahdev/opencode", parsed.kernels[1].ref)
    }

    @Test
    fun `parses wrapped list response with next page token`() {
        val body = """
            {"kernels":[{"id":7,"ref":"owner/demo","title":"Demo","author":"owner","totalVotes":5}],
             "nextPageToken":"abc"}
        """.trimIndent()
        val parsed = KaggleResponses.parseKernelList(body)
        assertEquals("owner/demo", parsed.kernels.single().ref)
        assertEquals("abc", parsed.nextPageToken)
    }

    @Test
    fun `parses list entries with snake case aliases and missing author`() {
        val body = """
            [{"id":"9","ref":"someone/cool-nb","title":"Cool","language":"r","kernel_type":"script",
              "total_votes":3,"current_version_number":2,"enable_gpu":"true","last_run_time":1765000000}]
        """.trimIndent()
        val kernel = KaggleResponses.parseKernelList(body).kernels.single()
        assertEquals(9L, kernel.id)
        assertEquals("someone", kernel.author)
        assertEquals("cool-nb", kernel.kernelSlug)
        assertEquals("r", kernel.language)
        assertEquals("script", kernel.kernelType)
        assertEquals(3, kernel.totalVotes)
        assertEquals(2, kernel.currentVersionNumber)
        assertTrue(kernel.enableGpu)
        assertFalse(kernel.lastRunTime.isNullOrBlank())
        assertTrue(kernel.lastRunTime!!.startsWith("2025-"))
    }

    @Test
    fun `parses legacy pull response with blob and metadata`() {
        val body = """
            {"blob":{"source":"{\"nbformat\":4,\"cells\":[]}","language":"python","kernelType":"notebook","slug":"demo"},
             "metadata":{"id":11,"ref":"owner/demo","title":"Demo NB","author":"owner","language":"python",
                         "kernelType":"notebook","totalVotes":4,"currentVersionNumber":1}}
        """.trimIndent()
        val pull = KaggleResponses.parseKernelPull(body)
        assertEquals("owner/demo", pull.metadata?.ref)
        assertEquals("Demo NB", pull.metadata?.title)
        assertEquals("python", pull.blob?.language)
        assertTrue(pull.blob!!.source.contains("\"cells\""))
    }

    @Test
    fun `parses pull response when source is a top level ipynb object`() {
        val body = """{"nbformat":4,"nbformat_minor":5,"cells":[{"cell_type":"markdown","source":["# Hi"]}]}"""
        val pull = KaggleResponses.parseKernelPull(body)
        assertEquals(null, pull.metadata)
        assertTrue(pull.blob!!.source.contains("# Hi"))
    }

    @Test
    fun `parses bare array files and output responses`() {
        val files = KaggleResponses.parseKernelFiles(
            """[{"name":"submission.csv","size":1024,"creationDate":"2026-12-01T00:00:00Z"}]"""
        )
        assertEquals("submission.csv", files.files.single().name)
        assertEquals(1024L, files.files.single().size)

        val output = KaggleResponses.parseKernelOutput(
            """[{"fileName":"submission.csv","url":"https://storage.googleapis.com/x?sig=1"}]"""
        )
        assertEquals("submission.csv", output.files.single().fileName)
        assertEquals("https://storage.googleapis.com/x?sig=1", output.files.single().url)
    }

    @Test
    fun `parses wrapped files and output responses`() {
        val files = KaggleResponses.parseKernelFiles(
            """{"files":[{"fileName":"model.pkl","size":"2048"}],"nextPageToken":"t"}"""
        )
        assertEquals("model.pkl", files.files.single().name)
        assertEquals(2048L, files.files.single().size)
        assertEquals("t", files.nextPageToken)

        val output = KaggleResponses.parseKernelOutput(
            """{"files":[{"file_name":"log.txt","url":"https://example.com/log"}],"log":"done"}"""
        )
        assertEquals("log.txt", output.files.single().fileName)
        assertEquals("done", output.log)
    }

    @Test
    fun `parses status response and tolerates junk`() {
        val status = KaggleResponses.parseKernelStatus("""{"status":"complete","failureMessage":null}""")
        assertEquals("complete", status.status)
        assertTrue(KaggleResponses.parseKernelList("not json").kernels.isEmpty())
        assertTrue(KaggleResponses.parseKernelFiles("").files.isEmpty())
    }

    @Test
    fun `parses internal ListSearchContent response`() {
        val body = """
            {
              "documents": [
                {
                  "id": 42,
                  "title": "My Private NB",
                  "slug": "my-private-nb",
                  "isPrivate": true,
                  "votes": 7,
                  "updateTime": "2026-12-20T01:02:03Z",
                  "ownerUser": {"userName": "alice", "displayName": "Alice"},
                  "enrichedInfo": {"url": "/code/alice/my-private-nb"}
                }
              ],
              "totalDocuments": 1
            }
        """.trimIndent()
        val parsed = KaggleResponses.parseSearchContentList(body)
        assertEquals(1, parsed.kernels.size)
        val item = parsed.kernels.single()
        assertEquals("alice/my-private-nb", item.ref)
        assertEquals("alice", item.owner)
        assertEquals("my-private-nb", item.kernelSlug)
        assertEquals("My Private NB", item.title)
        assertTrue(item.isPrivate)
        assertEquals(7, item.totalVotes)
    }

    @Test
    fun `parses internal GetKernelLandingPage shelves and deduplicates`() {
        val body = """
            {
              "shelves": [
                {
                  "label": "Trending",
                  "kernels": [
                    {
                      "id": 10,
                      "title": "Demo EDA",
                      "currentUrlSlug": "demo-eda",
                      "scriptUrl": "/code/bob/demo-eda",
                      "languageName": "Python",
                      "isNotebook": true,
                      "totalVotes": 99,
                      "lastRunTime": "2026-12-19T12:00:00Z",
                      "author": {"userName": "bob", "displayName": "Bob"}
                    },
                    {
                      "id": 10,
                      "title": "Demo EDA",
                      "currentUrlSlug": "demo-eda",
                      "scriptUrl": "/code/bob/demo-eda",
                      "author": {"userName": "bob"}
                    }
                  ]
                }
              ]
            }
        """.trimIndent()
        val parsed = KaggleResponses.parseLandingPage(body)
        assertEquals(1, parsed.kernels.size)
        val item = parsed.kernels.single()
        assertEquals("bob/demo-eda", item.ref)
        assertEquals("python", item.language)
        assertEquals("notebook", item.kernelType)
        assertEquals(99, item.totalVotes)
    }

    @Test
    fun `parses current user id`() {
        assertEquals(12345L, KaggleResponses.parseCurrentUserId("""{"id":12345,"userName":"demo"}"""))
    }

    @Test
    fun `parses internal GetKernel response`() {
        val body = """
            {
              "id": 98765,
              "title": "Private Experiment",
              "slug": "private-experiment",
              "url": "/code/alice/private-experiment",
              "isPrivate": true,
              "updatedTime": "2026-12-20T00:00:00Z",
              "author": {"userName": "alice", "displayName": "Alice"}
            }
        """.trimIndent()
        val parsed = KaggleResponses.parseKernel(body)
        assertEquals(98765L, parsed?.id)
        assertEquals("alice/private-experiment", parsed?.ref)
        assertEquals("Private Experiment", parsed?.title)
        assertTrue(parsed?.isPrivate == true)
    }

    @Test
    fun `parses internal GetOrCreateKernelSession draft sourceUrl`() {
        val body = """
            {
              "sessionId": 555,
              "sessionStatus": "CANCEL_ACKNOWLEDGED",
              "enableLsp": true,
              "draft": {
                "sequence": 1,
                "kernelVersionId": 100,
                "blob": {
                  "id": 200,
                  "sourceUrl": "https://storage.googleapis.com/example-bucket/draft.ipynb?sig=abc",
                  "settings": {
                    "sourceType": "EDITOR_TYPE_NOTEBOOK",
                    "language": "LANGUAGE_PYTHON",
                    "isInternetEnabled": true
                  }
                }
              }
            }
        """.trimIndent()
        val draft = KaggleResponses.parseKernelSession(body)
        assertEquals(555L, draft?.sessionId)
        assertEquals("https://storage.googleapis.com/example-bucket/draft.ipynb?sig=abc", draft?.sourceUrl)
        assertEquals("python", draft?.language)
        assertEquals("notebook", draft?.kernelType)
        assertTrue(draft?.isInternetEnabled == true)
    }

    @Test
    fun `parses internal GetKernelViewModel metadata and status`() {
        val body = """
            {
              "kernel": {
                "id": 777,
                "title": "Owned NB",
                "slug": "owned-nb",
                "url": "/code/alice/owned-nb",
                "isPrivate": true
              },
              "kernelRun": {
                "status": "COMPLETE",
                "sourceType": "EDITOR_TYPE_NOTEBOOK",
                "language": "LANGUAGE_PYTHON",
                "dateEvaluated": "2026-12-20T00:10:00Z",
                "renderedOutputUrl": "https://www.kaggleusercontent.com/kf/1/tok/__results__.html",
                "kernelVersionNumber": 3,
                "runInfo": {"dockerImageName": "gcr.io/kaggle-images/python:latest"}
              },
              "author": {"userName": "alice", "displayName": "Alice"},
              "renderableDataSources": [{"name": "Titanic"}],
              "voteButton": {"medalVotes": 4},
              "currentVersionNumber": 3
            }
        """.trimIndent()
        val vm = KaggleResponses.parseKernelViewModel(body)
        assertEquals("alice/owned-nb", vm?.metadata?.ref)
        assertTrue(vm?.metadata?.isPrivate == true)
        assertEquals("python", vm?.metadata?.language)
        assertEquals(3, vm?.metadata?.currentVersionNumber)
        assertEquals(4, vm?.metadata?.totalVotes)
        assertEquals("Titanic", vm?.metadata?.datasetDataSources)
        assertEquals("complete", vm?.status?.status)
    }

    @Test
    fun `parses accelerator quota statistics`() {
        val body = """
            {
              "quotaRefreshTime": "2026-12-26T00:00:00Z",
              "gpuQuota": {"timeUsed": "3600s", "totalTimeAllowed": "108000s", "timeReserved": "0s", "minimumTimeAllowed": "108000s"},
              "tpuQuota": {"timeUsed": "0s", "totalTimeAllowed": "72000s", "timeReserved": "0s", "minimumTimeAllowed": "72000s"}
            }
        """.trimIndent()
        val q = KaggleResponses.parseAcceleratorQuota(body)
        assertEquals(3600L, q?.gpuQuota?.usedSeconds)
        assertEquals(108000L, q?.gpuQuota?.totalSeconds)
        assertEquals(0L, q?.tpuQuota?.usedSeconds)
        assertEquals(72000L, q?.tpuQuota?.totalSeconds)
    }

    @Test
    fun `parses kernel versions list and draft update result`() {
        val versionsBody = """
            {
              "items": [
                {
                  "version": {"id": 11, "versionNumber": 2, "versionName": "Quick Run", "versionType": "QUICK", "linesTotal": 50, "linesInserted": 12},
                  "run": {"status": "COMPLETE", "dateEvaluated": "2026-12-20T01:00:00Z", "runInfo": {"runTimeSeconds": 14.5}},
                  "viewerUrl": "/code/alice/nb/versions/2"
                }
              ]
            }
        """.trimIndent()
        val versions = KaggleResponses.parseKernelVersions(versionsBody)
        assertEquals(1, versions.size)
        assertEquals(2, versions[0].versionNumber)
        assertEquals("complete", versions[0].status)
        assertEquals(50, versions[0].linesTotal)
        assertEquals(12, versions[0].linesInserted)

        val updateBody = """{"sequence": 9, "kernelVersionId": 123, "newSettings": {"isInternetEnabled": true, "dockerImageVersionId": 456}}"""
        val res = KaggleResponses.parseDraftUpdateResult(updateBody)
        assertEquals(9L, res?.sequence)
        assertEquals(123L, res?.kernelVersionId)
        assertEquals(true, res?.isInternetEnabled)
        assertEquals(456L, res?.dockerImageVersionId)
    }
}
