package network.sentinel.dvpn.core.sentinel.program

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.pda.Pda
import network.sentinel.dvpn.core.solana.programs.Programs
import network.sentinel.dvpn.core.solana.programs.TokenProgram2022
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient
import network.sentinel.dvpn.core.solana.transaction.AccountMeta
import network.sentinel.dvpn.core.solana.transaction.Instruction
import network.sentinel.dvpn.core.solana.transaction.SolanaTransaction
import network.sentinel.dvpn.core.solana.transaction.TxSigner
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.ChannelInfo
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import java.io.ByteArrayOutputStream

/**
 * On-chain client for the Sentinel dVPN program: instruction builders for the
 * channel lifecycle and account readers.
 *
 * Grant accounts: the IDL accepts an optional grant account for subsidized
 * usage. When the caller is the channel owner (no grant exists), the Solana
 * convention is to pass the System Program pubkey as a neutral, "absent"
 * grant: it is a funded account not owned by the dVPN program, so the program
 * treats it as no grant. This client always passes SystemProgram as the
 * grant.
 */
class SentinelProgramClient(private val rpc: SolanaRpcClient) {

    // ------------------------------------------------------------------
    // Instruction builders (accounts follow the IDL order)
    // ------------------------------------------------------------------

    /**
     * Builds the `openChannel` instruction.
     *
     * IDL account order: signer, config, owner, grant, user, node, channel,
     * vault, mint, owner_token, token_program, rent_payer, system_program.
     */
    fun openChannelInstruction(
        env: SentinelEnvironment,
        signerPubkey: Pubkey,
        nodePda: Pubkey,
        channelId: ByteArray,
        escrowBaseUnits: ULong,
        voucherSignerPubkey: Pubkey,
    ): Instruction {
        require(channelId.size == 32) { "channelId must be 32 bytes" }
        val configPda = findConfigPda(env)
        val userPda = findUserPda(env, signerPubkey)
        val channelPda = findChannelPda(env, signerPubkey, channelId)
        val vaultAta = deriveVaultAta(env)
        val ownerAta = deriveOwnerAta(env, signerPubkey)
        val data = ByteArrayOutputStream(8 + 32 + 8 + 1 + 32 + 32 + 32)
        data.write(AccountDiscriminants.OPEN_CHANNEL)
        data.write(channelId)
        data.writeU64Le(escrowBaseUnits)
        // PaymentTerms::Voucher variant tag (0).
        data.write(0)
        data.write(voucherSignerPubkey.bytes)
        data.write(signerPubkey.bytes) // channel_rent_recipient = signer
        data.write(signerPubkey.bytes) // user_rent_recipient = signer
        return Instruction(
            programId = env.programId,
            keys = listOf(
                AccountMeta(signerPubkey, writable = true, signer = true),
                AccountMeta(configPda, writable = false, signer = false),
                AccountMeta(signerPubkey, writable = false, signer = false),
                AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
                AccountMeta(userPda, writable = true, signer = false),
                AccountMeta(nodePda, writable = false, signer = false),
                AccountMeta(channelPda, writable = true, signer = false),
                AccountMeta(vaultAta, writable = true, signer = false),
                AccountMeta(env.mint, writable = false, signer = false),
                AccountMeta(ownerAta, writable = false, signer = false),
                AccountMeta(Programs.TOKEN_2022, writable = false, signer = false),
                AccountMeta(signerPubkey, writable = true, signer = true),
                AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
            ),
            data = data.toByteArray(),
        )
    }

    /**
     * Opens (and funds) a channel on-chain, waits for confirmation and
     * returns the channel PDA.
     */
    suspend fun openChannel(
        env: SentinelEnvironment,
        signer: TxSigner,
        nodePda: Pubkey,
        channelId: ByteArray,
        escrowBaseUnits: ULong,
        voucherSignerPubkey: Pubkey,
    ): Result<Pubkey> {
        val channelPda = findChannelPda(env, signer.publicKey, channelId)
        val instruction = openChannelInstruction(
            env = env,
            signerPubkey = signer.publicKey,
            nodePda = nodePda,
            channelId = channelId,
            escrowBaseUnits = escrowBaseUnits,
            voucherSignerPubkey = voucherSignerPubkey,
        )
        return signAndSend(env, signer, listOf(instruction)).map { channelPda }
    }

    /**
     * Builds the `startCloseChannel` instruction.
     *
     * IDL account order: signer, config, channel, grant.
     */
    fun startCloseChannelInstruction(
        env: SentinelEnvironment,
        signerPubkey: Pubkey,
        channelPda: Pubkey,
    ): Instruction = Instruction(
        programId = env.programId,
        keys = listOf(
            AccountMeta(signerPubkey, writable = true, signer = true),
            AccountMeta(findConfigPda(env), writable = false, signer = false),
            AccountMeta(channelPda, writable = true, signer = false),
            AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
        ),
        data = AccountDiscriminants.START_CLOSE_CHANNEL.copyOf(),
    )

    /** Starts the delayed channel close and waits for confirmation. */
    suspend fun startCloseChannel(
        env: SentinelEnvironment,
        signer: TxSigner,
        channelPda: Pubkey,
    ): Result<Unit> {
        val instruction = startCloseChannelInstruction(env, signer.publicKey, channelPda)
        return signAndSend(env, signer, listOf(instruction)).map { }
    }

    /**
     * Builds the `closeChannel` instruction (finalizes the close after the
     * rent delay).
     *
     * IDL account order: signer, config, channel, user, grant, node,
     * rent_recipient.
     */
    fun closeChannelInstruction(
        env: SentinelEnvironment,
        signerPubkey: Pubkey,
        channelPda: Pubkey,
        userPda: Pubkey,
        nodePda: Pubkey,
        rentRecipient: Pubkey,
    ): Instruction = Instruction(
        programId = env.programId,
        keys = listOf(
            AccountMeta(signerPubkey, writable = true, signer = true),
            AccountMeta(findConfigPda(env), writable = false, signer = false),
            AccountMeta(channelPda, writable = true, signer = false),
            AccountMeta(userPda, writable = true, signer = false),
            AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
            AccountMeta(nodePda, writable = false, signer = false),
            AccountMeta(rentRecipient, writable = false, signer = false),
        ),
        data = AccountDiscriminants.CLOSE_CHANNEL.copyOf(),
    )

    /** Finalizes the channel close and waits for confirmation. */
    suspend fun closeChannel(
        env: SentinelEnvironment,
        signer: TxSigner,
        channelPda: Pubkey,
        userPda: Pubkey,
        nodePda: Pubkey,
        rentRecipient: Pubkey,
    ): Result<Unit> {
        val instruction = closeChannelInstruction(
            env = env,
            signerPubkey = signer.publicKey,
            channelPda = channelPda,
            userPda = userPda,
            nodePda = nodePda,
            rentRecipient = rentRecipient,
        )
        return signAndSend(env, signer, listOf(instruction)).map { }
    }

    /**
     * Builds the `fundChannels` instruction topping up one channel.
     *
     * IDL account order: signer, config, owner, user, grant, vault, mint,
     * owner_token, token_program, then the funded channel as a remaining
     * (writable) account.
     */
    fun fundChannelsInstruction(
        env: SentinelEnvironment,
        signerPubkey: Pubkey,
        channelPda: Pubkey,
        amount: ULong,
    ): Instruction {
        val data = ByteArrayOutputStream(8 + 4 + 8)
        data.write(AccountDiscriminants.FUND_CHANNELS)
        data.write(borshVecU64(listOf(amount)))
        return Instruction(
            programId = env.programId,
            keys = listOf(
                AccountMeta(signerPubkey, writable = true, signer = true),
                AccountMeta(findConfigPda(env), writable = false, signer = false),
                AccountMeta(signerPubkey, writable = false, signer = false),
                AccountMeta(findUserPda(env, signerPubkey), writable = true, signer = false),
                AccountMeta(Pubkey.SYSTEM, writable = false, signer = false),
                AccountMeta(deriveVaultAta(env), writable = true, signer = false),
                AccountMeta(env.mint, writable = false, signer = false),
                AccountMeta(deriveOwnerAta(env, signerPubkey), writable = false, signer = false),
                AccountMeta(Programs.TOKEN_2022, writable = false, signer = false),
                AccountMeta(channelPda, writable = true, signer = false),
            ),
            data = data.toByteArray(),
        )
    }

    /** Tops up a channel and waits for confirmation. */
    suspend fun fundChannels(
        env: SentinelEnvironment,
        signer: TxSigner,
        channelPda: Pubkey,
        amount: ULong,
    ): Result<Unit> {
        val instruction = fundChannelsInstruction(env, signer.publicKey, channelPda, amount)
        return signAndSend(env, signer, listOf(instruction)).map { }
    }

    // ------------------------------------------------------------------
    // Account readers
    // ------------------------------------------------------------------

    /** Fetches and decodes a node account, or null when it does not exist. */
    suspend fun fetchNode(env: SentinelEnvironment, pda: Pubkey): Result<NodeInfo?> = runCatching {
        val account = rpc.getAccountInfo(pda) ?: return@runCatching null
        NodeInfo.decode(pda, account.first!!)
    }

    /** Fetches and decodes every listed-size node account of the program. */
    suspend fun queryNodes(env: SentinelEnvironment): Result<List<NodeInfo>> = runCatching {
        rpc.getProgramAccounts(
            env.programId,
            dataSize = AccountDiscriminants.NODE_DATA_SIZE,
        ).map { (pubkey, data) -> NodeInfo.decode(pubkey, data) }
    }

    /** Fetches and decodes a channel account, or null when it does not exist. */
    suspend fun fetchChannel(env: SentinelEnvironment, pda: Pubkey): Result<ChannelInfo?> = runCatching {
        val account = rpc.getAccountInfo(pda) ?: return@runCatching null
        ChannelInfo.decode(pda, account.first!!)
    }

    /** Returns the SOL balance of [owner] in lamports. */
    suspend fun solBalance(owner: Pubkey): Result<ULong> = runCatching { rpc.getBalance(owner) }

    /**
     * One DVPN token account of the wallet: its address and raw base-unit
     * amount. [isAta] marks the canonical associated token account (the one
     * the channel/escrow flows use).
     */
    data class DvpnAccount(
        val account: Pubkey,
        val amountBaseUnits: ULong,
        val isAta: Boolean,
    )

    /**
     * Returns the DVPN token balance of [owner] in base units, summed across
     * EVERY token account of the wallet for the mint.
     *
     * Why not just the ATA: on devnet, airdrop/faucet tooling frequently
     * credits auxiliary token accounts (fresh keypairs) instead of the
     * canonical associated token account — most circulating tDVPN lives in
     * such accounts. Reading only the ATA reported "0 DVPN" for wallets that
     * hold tokens; this mirrors what Solscan's token-accounts view shows.
     *
     * Amounts are raw mint base units — callers convert to whole tokens with
     * [SentinelEnvironment.decimals] (6 on Devnet), NEVER a hard-coded 10^8.
     */
    suspend fun dvpnTokenBalance(env: SentinelEnvironment, owner: Pubkey): Result<ULong> =
        runCatching { dvpnAccounts(env, owner).sumOf { it.amountBaseUnits } }

    /**
     * Lists all DVPN token accounts of [owner] with per-account amounts, the
     * ATA first. Empty list means the wallet truly holds no tDVPN.
     */
    suspend fun dvpnAccounts(
        env: SentinelEnvironment,
        owner: Pubkey,
    ): List<DvpnAccount> {
        val ata = deriveOwnerAta(env, owner)
        val accounts = rpc.getTokenAccountsByOwner(
            owner = owner,
            mint = env.mint,
            tokenProgram = Programs.TOKEN_2022,
        )
        return accounts
            .map { (account, amount) ->
                DvpnAccount(account = account, amountBaseUnits = amount, isAta = account == ata)
            }
            .sortedWith(compareByDescending<DvpnAccount> { it.isAta }.thenBy { it.amountBaseUnits })
    }

    /**
     * The on-chain decimals of the environment's DVPN mint. Lets callers
     * verify their configured [SentinelEnvironment.decimals] actually match
     * the deployed mint (a mismatch silently breaks every amount shown).
     */
    suspend fun mintDecimals(env: SentinelEnvironment): Result<Int> =
        runCatching { rpc.getMintDecimals(env.mint) }

    // ------------------------------------------------------------------
    // PDA helpers (public for reuse across modules)
    // ------------------------------------------------------------------

    /** Config PDA: seeds `[b"config"]`. */
    fun findConfigPda(env: SentinelEnvironment): Pubkey =
        Pda.findProgramAddress(
            listOf(byteArrayOf(99, 111, 110, 102, 105, 103)),
            env.programId,
        ).first

    /** User PDA: seeds `[b"user", owner]`. */
    fun findUserPda(env: SentinelEnvironment, owner: Pubkey): Pubkey =
        Pda.findProgramAddress(
            listOf(byteArrayOf(117, 115, 101, 114), owner.bytes), // b"user"
            env.programId,
        ).first

    /** Node PDA: seeds `[b"node", owner, nodeId]`. */
    fun findNodePda(env: SentinelEnvironment, owner: Pubkey, nodeId: ByteArray): Pubkey =
        Pda.findProgramAddress(
            listOf(byteArrayOf(110, 111, 100, 101), owner.bytes, nodeId), // b"node"
            env.programId,
        ).first

    /** Channel PDA: seeds `[b"channel", owner, channelId]`. */
    fun findChannelPda(env: SentinelEnvironment, owner: Pubkey, channelId: ByteArray): Pubkey =
        Pda.findProgramAddress(
            listOf(byteArrayOf(99, 104, 97, 110, 110, 101, 108), owner.bytes, channelId),
            env.programId,
        ).first

    /**
     * Vault ATA: the program treasury's associated token account for the DVPN
     * mint — ATA of the config PDA under Token-2022.
     */
    fun deriveVaultAta(env: SentinelEnvironment): Pubkey =
        TokenProgram2022.deriveAta(findConfigPda(env), env.mint, Programs.TOKEN_2022)

    /** The owner's associated token account for the DVPN mint. */
    fun deriveOwnerAta(env: SentinelEnvironment, owner: Pubkey): Pubkey =
        TokenProgram2022.deriveAta(owner, env.mint, Programs.TOKEN_2022)

    // ------------------------------------------------------------------
    // Signing / sending
    // ------------------------------------------------------------------

    private suspend fun signAndSend(
        env: SentinelEnvironment,
        signer: TxSigner,
        instructions: List<Instruction>,
    ): Result<String> = runCatching {
        val (blockhash, _) = rpc.getLatestBlockhash()
        val transaction = SolanaTransaction(
            feePayer = signer.publicKey,
            recentBlockhash = blockhash,
            instructions = instructions,
        )
        val signature = transaction.sign(signer)
        val wireBytes = transaction.fullTransaction(signer)
        rpc.sendTransaction(wireBytes)
        waitForConfirmation(signature)
        signature
    }

    private suspend fun waitForConfirmation(signature: String) {
        val deadline = System.currentTimeMillis() + CONFIRM_TIMEOUT_MS
        while (System.currentTimeMillis() < deadline) {
            val status = rpc.getSignatureStatuses(signature)
            val confirmation = status?.first
            if (confirmation == "confirmed" || confirmation == "finalized") return
            kotlinx.coroutines.delay(CONFIRM_POLL_INTERVAL_MS)
        }
        throw IllegalStateException(
            "transaction $signature not confirmed within ${CONFIRM_TIMEOUT_MS / 1000}s"
        )
    }

    /** Borsh `vec<u64>`: LE u32 length followed by LE u64 elements. */
    private fun borshVecU64(values: List<ULong>): ByteArray {
        val out = ByteArrayOutputStream(4 + 8 * values.size)
        var size = values.size
        repeat(4) {
            out.write(size and 0xff)
            size = size shr 8
        }
        values.forEach { out.writeU64Le(it) }
        return out.toByteArray()
    }

    private fun ByteArrayOutputStream.writeU64Le(value: ULong) {
        var v = value
        repeat(8) {
            write((v and 0xffu).toInt())
            v = v shr 8
        }
    }

    private companion object {
        const val CONFIRM_TIMEOUT_MS = 60_000L
        const val CONFIRM_POLL_INTERVAL_MS = 2_000L
    }
}
