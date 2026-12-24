package dev.mokksy.kotlin.client

/** For an unmatched request, the stub that came closest to matching it, and the conditions it failed. */
public class ClosestStub internal constructor(
    public val id: String,
    /** The stub's `name`, if it was registered with one. */
    public val name: String?,
    public val failed: List<String>,
) {
    override fun toString(): String = "ClosestStub(id=$id, name=$name, failed=$failed)"
}
