// tag::imports[]
import { Micronaut } from "java:io.micronaut.runtime";
import { SLF4JBridgeHandler } from "java:org.slf4j.bridge";
// end::imports[]

// tag::clazz[]
export default function main(args: string[]): void {
    // Bridge JUL to Slf4j
    SLF4JBridgeHandler.removeHandlersForRootLogger();
    SLF4JBridgeHandler.install();

    Micronaut.run(...args);
}
// end::clazz[]
