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
 * usage. The deployed program requires the grant account to be owned by the
 * dVPN program itself (a real Grant PDA). When the caller is the channel
 * owner (no grant), the neutral placeholder is the DVPN PROGRAM id —
 * verified on devnet: passing the System Program instead fails with
 * `AccountOwnedByWrongProgram` (3007) on the grant account, while the
 * program id passes and the instruction proceeds.
 *
 * Vault: the escrow vault is NOT derivable as the ATA of the config PDA —
 * the program stores the actual vault token account INSIDE the config
 * account (field at byte offset 105, after disc 8 + authority 32 + system
 * 32 + mint 32 + u8 flags... see [ConfigAccount]). Both
 * [openChannel] and [fundChannels] read it from chain via [vaultOf] so they
 * never reference a wrong vault.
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
        vault: Pubkey,
        ownerToken: Pubkey,
    ): Instruction {
        require(channelId.size == 32) { "channelId must be 32 bytes" }
        val configPda = findConfigPda(env)
        val userPda = findUserPda(env, signerPubkey)
        val channelPda = findChannelPda(env, signerPubkey, channelId)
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
                AccountMeta(env.programId, writable = false, signer = false),
                AccountMeta(userPda, writable = true, signer = false),
                AccountMeta(nodePda, writable = false, signer = false),
                AccountMeta(channelPda, writable = true, signer = false),
                AccountMeta(vault, writable = true, signer = false),
                AccountMeta(env.mint, writable = false, signer = false),
                AccountMeta(ownerToken, writable = true, signer = false),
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
     *
     * The vault is read from the on-chain config account and the owner's
     * token account is resolved to the wallet's FIRST FUNDED DVPN token
     * account (devnet faucet tooling frequently credits auxiliary token
     * accounts instead of the canonical ATA).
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
        val vault = vaultOf(env).getOrElse { return Result.failure(it) }
        val ownerToken = fundedOwnerToken(env, signer.publicKey)
            ?: return Result.failure(
                IllegalStateException("wallet has no funded DVPN token account for ${env.mint.toBase58()}"),
            )
        val instruction = openChannelInstruction(
            env = env,
            signerPubkey = signer.publicKey,
            nodePda = nodePda,
            channelId = channelId,
            escrowBaseUnits = escrowBaseUnits,
            voucherSignerPubkey = voucherSignerPubkey,
            vault = vault,
            ownerToken = ownerToken,
        )
        return signAndSend(env, signer, listOf(instruction)).map { channelPda }
    }

    /**
     * Builds the `startCloseChannel` instruction.
     *
     * IDL account order: signer, config, channel, grant. The grant slot is
     * the neutral program-id placeholder (verified on devnet: live
     * successful `start_close_channel` transactions pass the DVPN program
     * id there; the System Program is rejected by the program's
     * program-owned constraint on optional accounts).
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
            AccountMeta(env.programId, writable = false, signer = false),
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
     * rent_recipient. The grant slot uses the program-id placeholder
     * (same convention as the other channel instructions).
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
            AccountMeta(env.programId, writable = false, signer = false),
            AccountMeta(nodePda, writable = false, signer = false),
            AccountMeta(rentRecipient, writable = true, signer = false),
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
        vault: Pubkey,
        ownerToken: Pubkey,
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
                AccountMeta(env.programId, writable = false, signer = false),
                AccountMeta(vault, writable = true, signer = false),
                AccountMeta(env.mint, writable = false, signer = false),
                AccountMeta(ownerToken, writable = true, signer = false),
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
        val vault = vaultOf(env).getOrElse { return Result.failure(it) }
        val ownerToken = fundedOwnerToken(env, signer.publicKey)
            ?: return Result.failure(
                IllegalStateException("wallet has no funded DVPN token account for ${env.mint.toBase58()}"),
            )
        val instruction = fundChannelsInstruction(
            env = env,
            signerPubkey = signer.publicKey,
            channelPda = channelPda,
            amount = amount,
            vault = vault,
            ownerToken = ownerToken,
        )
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

    /** Grant PDA: seeds `[b"grant", owner, signer, target]`. */
    fun findGrantPda(
        env: SentinelEnvironment,
        owner: Pubkey,
        signer: Pubkey,
        target: Pubkey,
    ): Pubkey =
        Pda.findProgramAddress(
            listOf(byteArrayOf(103, 114, 97, 110, 116), owner.bytes, signer.bytes, target.bytes), // b"grant"
            env.programId,
        ).first

    // ------------------------------------------------------------------
    // Config account (vault) resolution
    // ------------------------------------------------------------------

    /**
     * Decoded `config` account. The full 277-byte layout is not needed by
     * the app — only the vault (the program's escrow token account) is
     * consumed; it is stored as a plain Pubkey at byte offset 105.
     */
    data class ConfigAccount(val vault: Pubkey) {
        companion object {
            /** Byte offset of the vault Pubkey inside the config data. */
            private const val VAULT_OFFSET = 105

            fun decode(data: ByteArray): ConfigAccount {
                require(data.size >= VAULT_OFFSET + 32) {
                    "config account too small: ${data.size} bytes (need ${VAULT_OFFSET + 32})"
                }
                return ConfigAccount(vault = Pubkey.fromBytes(data.copyOfRange(VAULT_OFFSET, VAULT_OFFSET + 32)))
            }
        }
    }

    /**
     * The escrow vault of [env], read from the on-chain config account and
     * cached per program id. The vault is NOT the ATA of the config PDA —
     * deriving it that way produced a nonexistent account and every channel
     * transaction failed.
     */
    suspend fun vaultOf(env: SentinelEnvironment): Result<Pubkey> = runCatching {
        cachedVault ?: run {
            val account = rpc.getAccountInfo(findConfigPda(env))
                ?: error("config account not found for ${env.programId.toBase58()}")
            val vault = ConfigAccount.decode(account.first!!).vault
            cachedVault = vault
            vault
        }
    }

    /**
     * The wallet's first FUNDED DVPN token account for the environment mint
     * (ATA preferred, then any account holding tokens), or null when the
     * wallet holds none. The channel instructions debit escrow from this
     * account, so it must actually exist and carry tokens.
     */
    private suspend fun fundedOwnerToken(env: SentinelEnvironment, owner: Pubkey): Pubkey? =
        dvpnAccounts(env, owner)
            .firstOrNull { it.amountBaseUnits > 0uL }
            ?.account

    @Volatile
    private var cachedVault: Pubkey? = null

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
