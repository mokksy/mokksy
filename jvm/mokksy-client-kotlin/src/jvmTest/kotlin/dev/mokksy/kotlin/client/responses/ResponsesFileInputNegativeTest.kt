package dev.mokksy.kotlin.client.responses

import com.openai.client.OpenAIClient
import com.openai.client.okhttp.OpenAIOkHttpClient
import com.openai.errors.NotFoundException
import com.openai.models.responses.EasyInputMessage
import com.openai.models.responses.ResponseCreateParams
import com.openai.models.responses.ResponseInputContent
import com.openai.models.responses.ResponseInputFile
import com.openai.models.responses.ResponseInputItem
import com.openai.models.responses.ResponseInputText
import dev.mokksy.kotlin.client.MokksyServer
import dev.mokksy.kotlin.client.openai.responses
import dev.mokksy.kotlin.client.openai.responds
import dev.mokksy.kotlin.client.start
import io.kotest.assertions.throwables.shouldThrow
import io.kotest.matchers.collections.shouldNotBeEmpty
import org.junit.jupiter.api.AfterAll
import org.junit.jupiter.api.BeforeEach
import org.junit.jupiter.api.Test
import org.junit.jupiter.api.TestInstance
import java.util.UUID
import kotlin.random.Random

@TestInstance(TestInstance.Lifecycle.PER_CLASS)
internal class ResponsesFileInputNegativeTest {
    // Negative scenarios produce unmatched requests, so this test owns an isolated server.
    private val mock = MokksyServer.start()

    private val client: OpenAIClient =
        OpenAIOkHttpClient
            .builder()
            .apiKey("dummy-key-for-tests")
            .baseUrl("${mock.baseUrl()}/v1")
            .build()

    private val imageResource = this.javaClass.getResource("/pipiro.jpg")!!
    private val filename = imageResource.file
    private val fileId = UUID.randomUUID().toString()
    private var temperatureValue: Double = -1.0
    private var maxCompletionTokensValue: Long = -1

    @BeforeEach
    suspend fun setupMock() {
        temperatureValue = Random.nextDouble(0.0, 1.0)
        maxCompletionTokensValue = Random.nextLong(100, 500)
        mock.openai().responses {
            temperature = temperatureValue
            model = "gpt-4o-mini"
            containsInputFileWithNamed(filename)
            containsInputFileWithId(fileId)
        } responds {
            assistantContent = "The file is an image."
        }
    }

    @AfterAll
    fun stopServer() = mock.close()

    @Test
    fun `Should miss file by id or name`() {
        // [CLIENT-27]
        client.responses().create(createParams(fileId, filename)).outputOrThrow().shouldNotBeEmpty()

        shouldThrow<NotFoundException> {
            client
                .responses()
                .create(createParams(UUID.randomUUID().toString(), filename))
                .error()
        }

        shouldThrow<NotFoundException> {
            client
                .responses()
                .create(createParams(fileId, "unrelated.jpg"))
                .error()
        }
    }

    private fun createParams(
        id: String,
        name: String,
    ): ResponseCreateParams {
        val input =
            ResponseCreateParams.Input.ofResponse(
                listOf(
                    ResponseInputItem.ofEasyInputMessage(
                        EasyInputMessage
                            .builder()
                            .role(EasyInputMessage.Role.USER)
                            .content(
                                EasyInputMessage.Content
                                    .ofResponseInputMessageContentList(
                                        listOf(
                                            ResponseInputContent.ofInputText(
                                                ResponseInputText
                                                    .builder()
                                                    .text("what's the file?")
                                                    .build(),
                                            ),
                                            ResponseInputContent.ofInputFile(
                                                ResponseInputFile
                                                    .builder()
                                                    .fileId(id)
                                                    .filename(name)
                                                    .build(),
                                            ),
                                        ),
                                    ),
                            ).build(),
                    ),
                ),
            )
        return ResponseCreateParams
            .builder()
            .temperature(temperatureValue)
            .maxOutputTokens(maxCompletionTokensValue)
            .model("gpt-4o-mini")
            .instructions("You are a file expert")
            .input(input)
            .build()
    }
}
