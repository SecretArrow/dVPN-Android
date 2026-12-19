package network.sentinel.dvpn.core.solana.rpc

/**
 * Error returned by a Solana JSON-RPC endpoint. [code] is the JSON-RPC error
 * code (for example -32005 for rate limiting) and the message carries the
 * endpoint's human readable description.
 */
class SolanaRpcException(val code: Int, message: String) :
    Exception("RPC $code: $message")
