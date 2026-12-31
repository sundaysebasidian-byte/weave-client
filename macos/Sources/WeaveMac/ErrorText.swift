import Foundation
import WeaveImport

/// An error in the chosen language. Messages keep their values apart where the source provides them.
func describe(_ error: Error) -> String {
    if let failure = error as? ImportFailure { return L(failure.template, arguments: failure.arguments) }
    return L(error.localizedDescription)
}
