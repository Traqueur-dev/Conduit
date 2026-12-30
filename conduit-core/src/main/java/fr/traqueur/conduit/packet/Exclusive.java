package fr.traqueur.conduit.packet;

/**
 * Makes the kinds of packets mutually exclusive: each one extends this interface with itself as
 * argument, and Java forbids a type to inherit a generic interface with two different arguments.
 *
 * @param <K> the kind
 */
interface Exclusive<K> {
}
