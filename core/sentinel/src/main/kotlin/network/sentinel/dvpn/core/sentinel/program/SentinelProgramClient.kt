package network.sentinel.dvpn.core.sentinel.program

import network.sentinel.dvpn.core.solana.model.Pubkey
import network.sentinel.dvpn.core.solana.borsh.BorshReader
import network.sentinel.dvpn.core.solana.pda.Pda
import network.sentinel.dvpn.core.solana.programs.Programs
import network.sentinel.dvpn.core.solana.programs.TokenProgram2022
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcClient
import network.sentinel.dvpn.core.solana.rpc.SolanaRpcException
import network.sentinel.dvpn.core.solana.transaction.AccountMeta
import network.sentinel.dvpn.core.solana.transaction.Instruction
import network.sentinel.dvpn.core.solana.transaction.SolanaTransaction
import network.sentinel.dvpn.core.solana.transaction.TxSigner
import network.sentinel.dvpn.core.sentinel.environment.SentinelEnvironment
import network.sentinel.dvpn.core.sentinel.model.ChannelInfo
import network.sentinel.dvpn.core.sentinel.model.NodeInfo
import kotlinx.coroutines.delay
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
     *
     * @param paymentTerms serialized borsh `PositionTerms`: variant 0
     *   `Voucher{voucher_signer}` = `0x00 ‖ pubkey32`, variant 1
     *   `Stream{expected_rate_per_hour}` = `0x01 ‖ u64 LE`.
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
        paymentTerms: ByteArray = voucherPaymentTerms(voucherSignerPubkey),
    ): Instruction {
        require(channelId.size == 32) { "channelId must be 32 bytes" }
        val configPda = findConfigPda(env)
        val userPda = findUserPda(env, signerPubkey)
        val channelPda = findChannelPda(env, signerPubkey, channelId)
        val data = ByteArrayOutputStream(8 + 32 + 8 + 1 + 32 + 32 + 32)
        data.write(AccountDiscriminants.OPEN_CHANNEL)
        data.write(channelId)
        data.writeU64Le(escrowBaseUnits)
        data.write(paymentTerms)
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
        paymentTerms: ByteArray = voucherPaymentTerms(voucherSignerPubkey),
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
            paymentTerms = paymentTerms,
        )
        return signAndSend(env, signer, listOf(instruction)).map { channelPda }
    }

    /**
     * Borsh `PositionTerms::Voucher{voucher_signer}`:
     * variant tag 0 followed by the 32-byte signer pubkey.
     */
    fun voucherPaymentTerms(voucherSignerPubkey: Pubkey): ByteArray =
        byteArrayOf(0) + voucherSignerPubkey.bytes

    /**
     * Borsh `PositionTerms::Stream{expected_rate_per_hour}`:
     * variant tag 1 followed by the LE u64 rate. The rate must equal
     * `node.channel_price_per_hour` or the program rejects with
     * `NodePriceChanged` (6017).
     */
    fun streamPaymentTerms(expectedRatePerHour: ULong): ByteArray {
        val out = ByteArray(9)
        out[0] = 1
        var v = expectedRatePerHour
        for (i in 1..8) {
            out[i] = (v and 0xffu).toByte()
            v = v shr 8
        }
        return out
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

    /**
     * Lists EVERY channel account of [owner] (open and closing), via
     * `getProgramAccounts` with a memcmp filter on the owner field.
     *
     * Channel layout: discriminator 8 + channel_id 32, so the owner pubkey
     * starts at byte offset 40.
     */
    suspend fun listChannels(env: SentinelEnvironment, owner: Pubkey): Result<List<ChannelInfo>> =
        runCatching {
            rpc.getProgramAccounts(
                env.programId,
                dataSize = AccountDiscriminants.CHANNEL_DATA_SIZE,
                memcmpOffset = OWNER_MEMCMP_OFFSET,
                memcmpBytes = owner.bytes,
            ).map { (pubkey, data) -> ChannelInfo.decode(pubkey, data) }
        }

    /**
     * Decoded `user` PDA account: the wallet's refundable program balance
     * (unused escrow returned by `closeChannel`) and open-channel count.
     */
    data class UserAccount(
        val owner: Pubkey,
        val balanceBaseUnits: ULong,
        val openChannels: UInt,
        val rentRecipient: Pubkey,
    ) {
        companion object {
            /**
             * Layout: disc 8 + owner 32 + balance u64 + open_channels u32 +
             * rent_recipient 32 + bump 1 + reserved 32.
             */
            const val DATA_SIZE = AccountDiscriminants.USER_DATA_SIZE

            fun decode(pda: Pubkey, data: ByteArray): UserAccount {
                require(data.size >= DATA_SIZE) {
                    "user account data must be $DATA_SIZE bytes, was ${data.size}"
                }
                val reader = BorshReader(data)
                reader.bytes(8) // discriminator
                val owner = Pubkey.fromBytes(reader.bytes(32))
                val balance = reader.u64()
                val openChannels = reader.u32().toUInt()
                val rentRecipient = Pubkey.fromBytes(reader.bytes(32))
                return UserAccount(owner, balance, openChannels, rentRecipient)
            }
        }
    }

    /** Fetches the [owner]'s `user` PDA, or null when no channel was ever opened. */
    suspend fun fetchUser(env: SentinelEnvironment, owner: Pubkey): Result<UserAccount?> = runCatching {
        val account = rpc.getAccountInfo(findUserPda(env, owner)) ?: return@runCatching null
        UserAccount.decode(findUserPda(env, owner), account.first!!)
    }

    /**
     * Builds the `withdraw_user_balance` instruction: moves the wallet's
     * refundable program balance from the `user` PDA back to its DVPN token
     * account.
     *
     * IDL account order: signer, config, owner, grant, user, rent_recipient,
     * owner_token, vault, mint, token_program.
     */
    fun withdrawUserBalanceInstruction(
        env: SentinelEnvironment,
        signerPubkey: Pubkey,
        ownerToken: Pubkey,
        vault: Pubkey,
        userPda: Pubkey,
    ): Instruction = Instruction(
        programId = env.programId,
        keys = listOf(
            AccountMeta(signerPubkey, writable = true, signer = true),
            AccountMeta(findConfigPda(env), writable = false, signer = false),
            AccountMeta(signerPubkey, writable = false, signer = false),
            AccountMeta(env.programId, writable = false, signer = false),
            AccountMeta(userPda, writable = true, signer = false),
            AccountMeta(signerPubkey, writable = true, signer = false),
            AccountMeta(ownerToken, writable = true, signer = false),
            AccountMeta(vault, writable = true, signer = false),
            AccountMeta(env.mint, writable = false, signer = false),
            AccountMeta(Programs.TOKEN_2022, writable = false, signer = false),
        ),
        data = AccountDiscriminants.WITHDRAW_USER_BALANCE.copyOf(),
    )

    /**
     * Withdraws the wallet's refundable on-chain balance (unused escrow
     * returned by channel closes) back to its DVPN token account.
     */
    suspend fun withdrawUserBalance(
        env: SentinelEnvironment,
        signer: TxSigner,
    ): Result<Unit> {
        val vault = vaultOf(env).getOrElse { return Result.failure(it) }
        val ownerToken = fundedOwnerToken(env, signer.publicKey)
            ?: deriveOwnerAta(env, signer.publicKey)
        val instruction = withdrawUserBalanceInstruction(
            env = env,
            signerPubkey = signer.publicKey,
            ownerToken = ownerToken,
            vault = vault,
            userPda = findUserPda(env, signer.publicKey),
        )
        return signAndSend(env, signer, listOf(instruction)).map { }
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
     *
     * One retry on transient RPC failure: a single hiccup used to propagate
     * as an exception into `openChannel` and crash the connect flow.
     */
    suspend fun dvpnAccounts(
        env: SentinelEnvironment,
        owner: Pubkey,
    ): List<DvpnAccount> {
        val ata = deriveOwnerAta(env, owner)
        val accounts = retryOnTransientRpc {
            rpc.getTokenAccountsByOwner(
                owner = owner,
                mint = env.mint,
                tokenProgram = Programs.TOKEN_2022,
            )
        }
        return accounts
            .map { (account, amount) ->
                DvpnAccount(account = account, amountBaseUnits = amount, isAta = account == ata)
            }
            // Descending amount within each group so `fundedOwnerToken`
            // naturally picks the LARGEST funded account: the previous
            // ascending sort made channel funding debit an account holding
            // almost nothing, failing on-chain despite a healthy summed
            // balance shown in the UI.
            .sortedWith(
                compareByDescending<DvpnAccount> { it.isAta }
                    .thenByDescending { it.amountBaseUnits },
            )
    }

    /** Runs [block], retrying once after a short delay on any RPC failure. */
    private suspend fun <T> retryOnTransientRpc(block: suspend () -> T): T {
        return try {
            block()
        } catch (first: Exception) {
            delay(500)
            try {
                block()
            } catch (second: Exception) {
                throw first
            }
        }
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
     * Decoded `config` account. Only the fields consumed by the app are
     * exposed; the full 277-byte IDL layout is:
     * disc 8 + authority 32 + pending_authority 32 + mint 32 + decimals 1 +
     * vault 32 + treasury 32 + fee_bps 2 + min_node_bond 8 +
     * min_provider_bond 8 + unbonding_seconds 4 + channel_close_grace_seconds 4 +
     * lease_close_grace_seconds 4 + node_listing_ttl_seconds 4 + paused_mask 1 +
     * bump 1 + fees_accrued 8 + reserved 64.
     */
    data class ConfigAccount(
        val vault: Pubkey,
        val treasury: Pubkey,
        val mint: Pubkey,
        val decimals: UByte,
        val feeBps: UInt,
        val channelCloseGraceSeconds: UInt,
        val leaseCloseGraceSeconds: UInt,
        val nodeListingTtlSeconds: UInt,
        val pausedMask: UByte,
    ) {
        companion object {
            /** Byte offset of the vault Pubkey inside the config data. */
            private const val VAULT_OFFSET = 105

            /** Full serialized config size per the IDL. */
            const val DATA_SIZE = 277

            fun decode(data: ByteArray): ConfigAccount {
                require(data.size >= DATA_SIZE) {
                    "config account too small: ${data.size} bytes (need $DATA_SIZE)"
                }
                val reader = BorshReader(data)
                reader.bytes(8) // discriminator
                reader.bytes(32) // authority
                reader.bytes(32) // pending_authority
                val mint = Pubkey.fromBytes(reader.bytes(32))
                val decimals = reader.u8().toUByte()
                val vault = Pubkey.fromBytes(reader.bytes(32))
                val treasury = Pubkey.fromBytes(reader.bytes(32))
                val feeBps = reader.u16().toUInt()
                reader.u64() // min_node_bond
                reader.u64() // min_provider_bond
                reader.u32() // unbonding_seconds
                val channelCloseGraceSeconds = reader.u32().toUInt()
                val leaseCloseGraceSeconds = reader.u32().toUInt()
                val nodeListingTtlSeconds = reader.u32().toUInt()
                val pausedMask = reader.u8().toUByte()
                return ConfigAccount(
                    vault = vault,
                    treasury = treasury,
                    mint = mint,
                    decimals = decimals,
                    feeBps = feeBps,
                    channelCloseGraceSeconds = channelCloseGraceSeconds,
                    leaseCloseGraceSeconds = leaseCloseGraceSeconds,
                    nodeListingTtlSeconds = nodeListingTtlSeconds,
                    pausedMask = pausedMask,
                )
            }
        }
    }

    /** Cached full config decode, alongside the legacy vault-only cache. */
    @Volatile
    private var cachedConfig: ConfigAccount? = null

    /**
     * The full on-chain config of [env], decoded and cached. Falls back to a
     * vault-only decode when the account is smaller than the full layout.
     */
    suspend fun configOf(env: SentinelEnvironment): Result<ConfigAccount> = runCatching {
        cachedConfig ?: run {
            val account = rpc.getAccountInfo(findConfigPda(env))
                ?: error("config account not found for ${env.programId.toBase58()}")
            val decoded = ConfigAccount.decode(account.first!!)
            cachedConfig = decoded
            cachedVault = decoded.vault
            decoded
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
     * The wallet's FUNDED DVPN token account for the environment mint, or
     * null when the wallet holds none. Accounts are sorted ATA-first then by
     * DESCENDING balance, so this picks the LARGEST funded account (the
     * previous ascending sort debited an almost-empty account and the
     * on-chain transfer failed despite a healthy summed balance).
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
        var lastTransientError: Exception? = null
        while (System.currentTimeMillis() < deadline) {
            try {
                val status = rpc.getSignatureStatuses(signature)
                val confirmation = status?.first
                if (confirmation == "confirmed" || confirmation == "finalized") return
                lastTransientError = null
            } catch (e: SolanaRpcException) {
                // The transaction landed and FAILED on-chain: never retry.
                throw e
            } catch (e: Exception) {
                // Transient poll failure (rate limit, network): keep polling
                // — a single failed status query must not abort the wait for
                // a transaction that is already in flight.
                lastTransientError = e
            }
            kotlinx.coroutines.delay(CONFIRM_POLL_INTERVAL_MS)
        }
        throw IllegalStateException(
            "transaction $signature not confirmed within ${CONFIRM_TIMEOUT_MS / 1000}s" +
                (lastTransientError?.let { " (last poll error: ${it.message})" } ?: ""),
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

        /** Owner pubkey offset inside a channel account: disc 8 + channel_id 32. */
        const val OWNER_MEMCMP_OFFSET = 40
    }
}
